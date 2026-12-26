"""Loopback transport checks for the packaged yt-dlp archive and host FFmpeg.

The baseline checks video-only transfer. A second pass uses the exact selector
from LinkQualityTest with a generated silent audio track and measured file
metadata or real local manifests. No platform access or Android playback.
"""
import hashlib
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import os
from pathlib import Path
import subprocess as sp
import sys
import tempfile
import threading

from engine_check import ASSETS, ENGINE, ROOT

VIDEO = ASSETS / 'check.mp4'
MIME = {'.mp4': 'video/mp4', '.webm': 'video/webm', '.mkv': 'video/x-matroska',
        '.mov': 'video/quicktime', '.m3u8': 'application/vnd.apple.mpegurl',
        '.mpd': 'application/dash+xml', '.ts': 'video/mp2t', '.m4s': 'video/iso.segment'}
DIRECT = ('mp4', 'webm', 'mkv', 'mov')


def fixtures(folder, audio):
    def generate(source, *opts):
        sound = ['-an']
        if audio:
            if source == VIDEO:
                sound = ['-f', 'lavfi', '-i', 'anullsrc=r=48000:cl=stereo:d=2',
                         '-map', '1:a:0', '-c:a', 'aac']
            else:
                sound = ['-map', '0:a:0', '-c:a', 'libopus' if opts[-1].endswith('.webm') else 'copy']
        sp.run(['ffmpeg', '-nostdin', '-v', 'error', '-threads', '1', '-i', str(source),
                *sound, '-map', '0:v:0', '-threads', '1', *opts], check=True, cwd=folder, timeout=15)

    # Place a keyframe every second, so both adaptive transports must fetch two segments.
    generate(VIDEO, '-c:v', 'libx264', '-preset', 'ultrafast', '-g', '15', '-sc_threshold', '0', 'test.mp4')
    generate('test.mp4', '-c:v', 'libvpx-vp9', '-deadline', 'realtime', '-cpu-used', '8', 'test.webm')
    for ext in ('mkv', 'mov'):
        generate('test.mp4', '-c:v', 'copy', 'test.' + ext)
    generate('test.mp4', '-c:v', 'copy', '-f', 'hls', '-hls_time', '1', '-hls_playlist_type', 'vod', 'hls.m3u8')
    generate('test.mp4', '-c:v', 'copy', '-f', 'dash', '-seg_duration', '1', 'dash.mpd')
    payload = {'/' + f.name: f.read_bytes() for f in folder.iterdir()}
    assert sum(map(len, payload.values())) < 2_000_000
    payload['/truncated.mp4'] = payload['/test.mp4']
    payload['/missing.m3u8'] = payload['/hls.m3u8'].replace(b'hls1.ts', b'missing.ts')
    assert b'missing.ts' in payload['/missing.m3u8']
    if audio:
        # A plain media playlist contains no dimensions. Real HLS master playlists
        # describe each variant so the quality cap can be enforced.
        for variant in ('hls', 'missing'):
            payload[f'/master-{variant}.m3u8'] = (
                '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=600000,RESOLUTION=320x180,'
                f'CODECS="avc1.42C00C,mp4a.40.2"\n{variant}.m3u8\n').encode()
    return payload


class LocalMedia(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        body = self.server.payload.get(self.path)
        self.server.requests.append((self.command, self.path))
        if body is None:
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header('Content-Type', MIME[Path(self.path).suffix])
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        if self.command == 'GET':
            self.wfile.write(body[:128] if self.path == '/truncated.mp4' else body)

    do_HEAD = do_GET


def probe(file, container, audio):
    report = json.loads(sp.check_output(['ffprobe', '-v', 'error', '-threads', '1', '-count_frames',
        '-show_entries', 'format=format_name,duration:format_tags=major_brand:stream=codec_type,codec_name,nb_read_frames',
        '-of', 'json', str(file)], timeout=15))
    stream, = (s for s in report['streams'] if s['codec_type'] == 'video')
    tracks = [s for s in report['streams'] if s['codec_type'] == 'audio']
    assert len(tracks) == int(audio)
    if audio:
        assert tracks[0]['codec_name'] == ('opus' if container == 'webm' else 'aac')
        assert int(tracks[0]['nb_read_frames']) > 0
    assert stream['codec_name'] == ('vp9' if container == 'webm' else 'h264')
    frames = int(stream['nb_read_frames'])
    duration = float(report['format']['duration'])
    assert frames == 30 and abs(duration - 2) < 0.1
    # ffprobe shares one demuxer name for MP4/MOV and another for WebM/Matroska.
    formats = report['format']['format_name'].split(',')
    if container in ('mp4', 'mov'):
        assert container in formats
        brand = report['format']['tags']['major_brand'].strip()
        expected = ('qt',) if container == 'mov' else ('isom', 'iso5', 'iso6', 'mp41', 'mp42')
        assert brand in expected
    else:
        brand = 'webm' if container == 'webm' else 'matroska'
        header = file.read_bytes()[:128]
        assert brand in formats and b'\x42\x82' + bytes([128 + len(brand)]) + brand.encode() in header
    sp.run(['ffmpeg', '-nostdin', '-v', 'error', '-xerror', '-threads', '1', '-i', str(file),
            '-threads', '1', '-f', 'null', '-'], check=True, timeout=15)
    return dict(container=container, brand=brand, video=stream['codec_name'], duration=duration,
                audio=tracks[0]['codec_name'] if audio else None,
                decoded_frames=frames, bytes=file.stat().st_size)


def direct_info(work, url, ext):
    # A bare HTTP response has no quality information. Supply the same fields a
    # site extractor would provide, using the actual encoded streams.
    source = work.parent / ('test.' + ext)
    streams = json.loads(sp.check_output(['ffprobe', '-v', 'error', '-threads', '1',
        '-show_entries', 'stream=codec_type,codec_name,width,height', '-of', 'json',
        str(source)], timeout=15))['streams']
    video, = (s for s in streams if s['codec_type'] == 'video')
    audio, = (s for s in streams if s['codec_type'] == 'audio')
    fmt = dict(format_id='muxed', url=url, ext=ext, width=video['width'], height=video['height'],
               vcodec=video['codec_name'], acodec=audio['codec_name'])
    info = dict(id='test', title='Fixture', extractor='generic', extractor_key='Generic',
                webpage_url=url, formats=[fmt])
    path = work / 'metadata.json'
    path.write_text(json.dumps(info))
    return ['--load-info-json', str(path)]


def exercise(server, work, name, path, container, selector):
    server.requests.clear()
    audio = selector != 'bv*'
    if audio and path.endswith('.m3u8'):
        path = 'master-' + path
    url = f'http://127.0.0.1:{server.server_port}/{path}'
    work.mkdir()
    # Restrict the generic extractor to local, generated fixtures. No platform
    # extractors, external configuration, proxies, or remote plugin directories.
    args = [sys.executable, str(ENGINE), '--ignore-config', '--no-cache-dir', '--no-plugin-dirs',
            '--proxy', '', '--use-extractors', 'generic', '--no-playlist', '--retries', '0',
            '--socket-timeout', '4', '--fragment-retries', '0', '--abort-on-unavailable-fragments',
            '--concurrent-fragments', '1', '--no-simulate', '--no-progress', '-f', selector,
            '--merge-output-format', 'mp4/webm/mkv', '-o', 'clip.%(ext)s']
    if audio and name in (*DIRECT, 'interrupted_http'):
        args.extend(direct_info(work, url, container or 'mp4'))
    else:
        args.extend(['--', url])
    env = {k: v for k, v in os.environ.items() if not k.lower().endswith('_proxy')}
    job = sp.run(args, cwd=work, env=env, capture_output=True, timeout=30)
    files = [f for f in work.iterdir() if f.stem == 'clip' and f.suffix[1:] in DIRECT]
    fetched = {p for method, p in server.requests if method == 'GET'}
    assert '/' + path in fetched, (name, job.stderr.decode(errors='replace')[-350:])
    if not container:
        if path.endswith('.m3u8'):
            assert {'/hls0.ts', '/missing.ts'} <= fetched
        assert job.returncode != 0 and not files, name
        return dict(case=name, rejected=True, published=False)
    if job.returncode:
        raise RuntimeError(job.stderr.decode(errors='replace')[-350:])
    output, = files
    assert output.name == 'clip.' + container, output.name
    result = dict(case=name, **probe(output, container, audio))
    if name in DIRECT:
        assert output.read_bytes() == server.payload['/' + path]
        result['identical'] = True
    else:
        suffix = '.ts' if name == 'hls' else '.m4s'
        parts = {p for p in server.payload if p.endswith(suffix) and 'init' not in p}
        assert len(parts) >= 2 and parts <= fetched, (name, parts, fetched)
        result['segments'] = len(parts)
    return result


def run(selector):
    with tempfile.TemporaryDirectory(dir=ROOT) as temp, HTTPServer(('127.0.0.1', 0), LocalMedia) as server:
        root = Path(temp)
        server.payload = fixtures(root, selector != 'bv*')
        server.requests = []
        worker = threading.Thread(target=server.serve_forever, args=(.05,), daemon=True)
        worker.start()
        try:
            cases = [(ext, 'test.' + ext, ext) for ext in DIRECT]
            cases += [('hls', 'hls.m3u8', 'mp4'), ('dash', 'dash.mpd', 'mp4'),
                      ('interrupted_http', 'truncated.mp4', None), ('missing_hls_segment', 'missing.m3u8', None)]
            return [exercise(server, root / name, name, path, ext, selector)
                    for name, path, ext in cases]
        finally:
            server.shutdown()
            worker.join()


def main():
    selector = (ROOT / 'app/build/qa/selector-720.txt').read_text().strip()
    assert 'height<=720' in selector and 'width<=720' in selector
    return dict(engine_sha256=hashlib.sha256(ENGINE.read_bytes()).hexdigest(),
                network='loopback', source='synthetic video with generated silence',
                selector=selector, android_selector_tested=True,
                metadata='ffprobe for direct files, master playlists for HLS, MPD for DASH',
                cases=run(selector), baseline=dict(source='synthetic video only', selector='bv*', cases=run('bv*')))


if __name__ == '__main__':
    print(json.dumps(main(), indent=2))
