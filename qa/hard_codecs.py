"""Download independent synthetic 8K and silent audio tracks, mux and decode them."""
from http.server import HTTPServer
import json
from pathlib import Path
import subprocess as sp
import sys
import tempfile
import threading

from container_checks import LocalMedia, MIME
from engine_check import ENGINE

MIME[".m4a"] = "audio/mp4"

CASES = {
    'h264': ('libx264', 'mp4', ['-preset', 'ultrafast']),
    'hevc': ('libx265', 'mp4', ['-preset', 'ultrafast', '-tag:v', 'hvc1',
                               '-x265-params', 'pools=2:frame-threads=1:log-level=error']),
    'vp9': ('libvpx-vp9', 'webm', ['-deadline', 'realtime', '-cpu-used', '8',
                                  '-row-mt', '1', '-tile-columns', '2']),
    'av1': ('libaom-av1', 'mp4', ['-usage', 'realtime', '-cpu-used', '8', '-tiles', '2x2']),
}


def run(codec, settings):
    encoder, ext, opts = settings
    audio, sound, audio_encoder = ('m4a', 'aac', 'aac') if ext == 'mp4' else ('webm', 'opus', 'libopus')
    with tempfile.TemporaryDirectory() as tmp, HTTPServer(('127.0.0.1', 0), LocalMedia) as server:
        work = Path(tmp)
        video = work / ('v.' + ext)
        track = work / ('a.' + audio)
        ff = ['ffmpeg', '-v', 'error', '-nostdin']
        sp.run([*ff, '-f', 'lavfi', '-i', 'testsrc2=size=7680x4320:rate=8:duration=1',
                '-threads', '2', '-c:v', encoder, *opts, '-pix_fmt', 'yuv420p', '-an', str(video)],
               timeout=300, check=True)
        sp.run([*ff, '-f', 'lavfi', '-i', 'anullsrc=r=48000:cl=stereo:d=1',
                '-threads', '1', '-c:a', audio_encoder, str(track)], timeout=20, check=True)
        server.requests = []
        server.payload = {'/' + file.name: file.read_bytes() for file in (video, track)}
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        root = f'http://127.0.0.1:{server.server_port}/'
        formats = [
            dict(format_id='v', url=root+video.name, ext=ext, width=7680, height=4320,
                 vcodec=codec, acodec='none', filesize=video.stat().st_size),
            dict(format_id='a', url=root+track.name, ext=audio, vcodec='none',
                 acodec=sound, filesize=track.stat().st_size),
        ]
        (work / 'case.json').write_text(json.dumps(dict(id='local', title='Fixture', extractor='generic',
                extractor_key='Generic', webpage_url=root, formats=formats)))
        cmd = [sys.executable, str(ENGINE), '--ignore-config', '--no-cache-dir', '--no-plugin-dirs',
               '--proxy', '', '--use-extractors', 'generic', '--retries', '0', '--no-playlist',
               '--load-info-json', 'case.json', '--no-simulate', '--no-progress',
               '-f', 'v+a', '--merge-output-format', ext, '-o', 'saved.%(ext)s']
        try:
            job = sp.run(cmd, capture_output=True, cwd=work, timeout=120)
            assert job.returncode == 0, job.stderr[-300:]
        finally:
            server.shutdown()
            thread.join()
        assert {url for method, url in server.requests if method == 'GET'} == set(server.payload)
        output = work / ('saved.' + ext)
        streams = json.loads(sp.check_output(['ffprobe', '-v', 'error', '-show_entries',
            'stream=codec_name,codec_type,width,height', '-of', 'json', str(output)], timeout=20))['streams']
        v, = (stream for stream in streams if stream['codec_type'] == 'video')
        a, = (stream for stream in streams if stream['codec_type'] == 'audio')
        assert v['width'] == 7680 and v['height'] == 4320 and v['codec_name'] == codec and a['codec_name'] == sound
        status = sp.check_output([*ff, '-xerror', '-threads', '2', '-i', str(output), '-map', '0:v:0',
            '-map', '0:a:0', '-fps_mode', 'passthrough', '-progress', 'pipe:1', '-nostats', '-f', 'null', '-'],
            text=True, timeout=180)
        assert int([line[6:] for line in status.splitlines() if line.startswith('frame=')][-1]) == 8
        return dict(streams=streams, bytes=output.stat().st_size, decoded_frames=8, container=ext)


if __name__ == '__main__':
    print(json.dumps(dict(network='loopback', source='testsrc2 + generated silence',
                          cases={name: run(name, cfg) for name, cfg in CASES.items()}), indent=2))
