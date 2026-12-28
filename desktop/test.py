"""Run an offline end-to-end test of the built desktop code. The only server is loopback."""
import argparse
import filecmp
from array import array
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import shutil
import subprocess as sp
import tempfile
import threading
from build import artifact, OUT, ROOT

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--rows', type=int, default=10000)
parser.add_argument('--headless', action='store_true')
parser.add_argument('--no-ui', action='store_true')
parser.add_argument('--audio', action='store_true', help='Exercise M4A and MP3 using a synthetic tone from the bundled FFmpeg')
args = parser.parse_args()
platform = 'windows' if os.name == 'nt' else 'linux'
app = OUT / platform / 'YouKach'
seed = ROOT / 'app/src/debug/assets/check.mp4'
video = seed.read_bytes()
media = {'/video.mp4': ('video/mp4', video)}
ffmpeg = str(app/'bin'/('ffmpeg.exe' if os.name=='nt' else 'ffmpeg'))
probe = str(app/'bin'/('ffprobe.exe' if os.name=='nt' else 'ffprobe'))


def audio_fixtures(dest, base, silent):
    """Local synthetic tone, once in each of the three download paths."""
    def generate(name, mime, *args):
        sp.run([ffmpeg, '-nostdin', '-v', 'error', *args, '-threads', '1', name],
               cwd=dest, timeout=30, check=True)
        media['/'+name] = mime, (dest/name).read_bytes()
        return dict(url=base+'/'+name, filesize=len(media['/'+name][1]), protocol='http')

    def combined_track(name, codec):
        mixed = generate('mixed-'+codec+'.mp4', 'video/mp4', '-i', str(seed), '-i', name,
                         '-map', '0:v:0', '-map', '1:a:0', '-c', 'copy')
        return dict(silent, **mixed, acodec=codec)

    def tone(name, mime, codec, *options):
        file = generate(name, mime, '-f', 'lavfi', '-i', 'sine=frequency=700:duration=2', *options)
        return dict(file, ext=name.split('.')[-1], acodec=codec, vcodec='none', format_id=codec)

    aac = tone('tone.m4a','audio/mp4','aac','-ac','2','-c:a','aac')
    other = tone('tone.webm','audio/webm','opus','-ac','2','-ar','48000','-c:a','libopus')
    mp3 = tone('tone.mp3','audio/mpeg','mp3','-ac','2','-c:a','libmp3lame','-b:a','128k')
    mono = tone('mono.m4a','audio/mp4','aac','-ac','1','-c:a','aac')
    combined = combined_track('tone.m4a','aac')
    return {1:[combined], 2:[other, combined], 3:[aac, combined], 4:[aac, other, combined],
            5:[other], 6:[dict(silent, acodec='aac')], 7:[mp3], 8:[combined_track('tone.mp3','mp3')], 9:[mono]}


def verify_audio(dest):
    def audio_output(path, *options):
        return sp.check_output([ffmpeg, '-nostdin', '-v', 'error', '-i', str(path), '-map', '0:a:0',
                                *options, '-'], timeout=15)

    def packet_hash(path):
        return audio_output(path, '-c:a', 'copy', '-f', 'hash', '-hash', 'sha256')

    decoded_ms = []
    packet_matches = 0
    for ext, codec, count in [('m4a','aac',3), ('mp3','mp3',6)]:
        files = [*dest.glob('audio/*.'+ext), *dest.glob('YouKach/Аудио/*.'+ext), *dest.glob('restart/Аудио/*.'+ext)]
        if len(files) != count + 2 + (0 if args.no_ui else 4):
            raise AssertionError(files)
        for path in files:
            fixture = int(path.stem.split()[-1])
            details = sp.check_output([probe, '-v', 'error', '-show_entries',
                'stream=codec_type,codec_name,duration,bit_rate,channels,sample_rate', '-of', 'json', str(path)], timeout=15)
            track, = json.loads(details)['streams']
            if track['codec_type'] != 'audio' or track['codec_name'] != codec:
                raise AssertionError(track)
            # These inputs are two-second tones. Allow encoder delay and padding.
            if abs(float(track['duration']) - 2) > 0.1:
                raise AssertionError(track)
            if track['channels'] != (1 if fixture==9 else 2):
                raise AssertionError(track)
            if fixture!=4 and int(track['sample_rate']) != (48000 if fixture in (2,5) else 44100):
                raise AssertionError(track)
            if codec=='mp3' and int(track['bit_rate']) != (128000 if fixture in (7,8) else 320000):
                raise AssertionError(track)
            if (codec=='mp3' and fixture in (7,8)) or (codec=='aac' and fixture==1):
                if packet_hash(path) != packet_hash(dest/('tone.'+ext)):
                    raise AssertionError('Compressed audio changed during remux')
                packet_matches += 1
            pcm = array('h', audio_output(path, '-ac', '1', '-ar', '8000', '-f', 's16le'))
            if abs(len(pcm) - 16000) > 800:
                raise AssertionError(f'Unexpected decoded sample count {len(pcm)}')
            decoded_ms.append(len(pcm) / 8)
            for start in range(0, len(pcm) - 799, 800):
                block = pcm[start:start+800]
                if not 1000 < max(map(abs, block)) < 10000:
                    raise AssertionError(f'Unexpected tone level at {start//8} ms')
            # The central second contains 700 cycles even when the codec pads the edges.
            crossings = sum(a <= 0 < b for a,b in zip(pcm[4000:12000], pcm[4001:12001]))
            if abs(crossings - 700) > 1:
                raise AssertionError(f'Unexpected tone frequency {crossings} Hz')
    return dict(files=len(decoded_ms), packet_matches=packet_matches, tone_hz=700,
                block_ms=100, min_ms=min(decoded_ms), max_ms=max(decoded_ms))


class Video(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        if self.path not in media:
            return self.send_error(404)
        mime, data = media[self.path]
        self.send_response(200)
        self.send_header('Content-Type', mime)
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        if self.command != 'HEAD':
            self.wfile.write(data)

    do_HEAD = do_GET


with tempfile.TemporaryDirectory() as tmp, ThreadingHTTPServer(('127.0.0.1',0),Video) as listener:
    dest = Path(tmp)
    url = f'http://127.0.0.1:{listener.server_port}/video.mp4'
    fmt = dict(url=url, format_id='v', vcodec='h264', acodec='none', ext='mp4', filesize=len(video),
               height=180, width=320, protocol='http')
    common = dict(extractor='generic', extractor_key='Generic', webpage_url=url)
    samples = audio_fixtures(dest, url.rsplit('/',1)[0], fmt) if args.audio else {}
    def clip(n):
        return dict(**common, id=f'qa{n:09d}', title=f'Локальный ролик {n}', duration=2,
                    formats=samples.get(n, [fmt]))
    (dest/'list.json').write_text(json.dumps(dict(**common, _type='playlist', id='local',
        title='Тестовая подборка', entries=[clip(n) for n in (1,2,2,3)])))
    (dest/'clip.json').write_text(json.dumps(clip(0)))
    for i in samples or (1,2,3):
        (dest/f'{i}.json').write_text(json.dumps(clip(i)))
    shutil.copyfile(seed,dest/'seed.mp4')
    shutil.copyfile(ROOT/'app/src/test/resources/video-sites.tsv',dest/'cases.tsv')
    result = OUT / ('checks-' + platform)
    result.mkdir(exist_ok=True)
    thread = threading.Thread(target=listener.serve_forever,daemon=True)
    thread.start()
    try:
        # Fedora tests run against the read-only installation under /opt.
        jar=app/'lib/youkach.jar'
        if not jar.is_file() or not filecmp.cmp(OUT/'youkach.jar',jar,shallow=False):
            shutil.copyfile(OUT/'youkach.jar',jar)
        java = app / ('runtime/bin/java.exe' if os.name=='nt' else 'runtime/bin/java')
        settings = ['--add-modules=javafx.controls', '-Djava.io.tmpdir='+tmp]
        cp = [str(OUT/'probe.jar'), 'lib/*']
        if args.headless:
            settings.append('--patch-module=javafx.graphics=' + str(artifact('openjfx-monocle')))
            settings += ['-Dglass.platform=Monocle','-Dmonocle.platform=Headless','-Dprism.order=sw',
                         '-Dmonocle.screen.size=1280x920']
        sp.run([str(java),'-Xmx384m','-Dfile.encoding=UTF-8',*settings,'-cp',os.pathsep.join(cp),
            'ru.youkach.app.ProbeKt',tmp,str(result),str(args.rows),'off' if args.no_ui else 'ui',
            'audio' if args.audio else 'video'],
            cwd=app,timeout=3200 if args.rows >= 500000 else 850,check=True,
            env=dict(os.environ, TMPDIR=tmp, TEMP=tmp, TMP=tmp))
        if any(dest.glob('youkach-tool-*')) or any(dest.glob('_MEI*')):
            raise AssertionError('Temporary tool directory not removed')
    finally:
        listener.shutdown()
        thread.join()
        listener.server_close()
    if args.audio:
        # A fresh process, no listener and no extractor metadata. Any source lookup must fail.
        for info in dest.glob('*.json'):
            info.unlink()
        sp.run([str(java),'-Xmx256m','-Dfile.encoding=UTF-8','-Djava.io.tmpdir='+tmp,'-cp',os.pathsep.join(cp),
                'ru.youkach.app.AudioRetryKt',tmp], cwd=app,timeout=120,check=True)
        measurements = verify_audio(dest)
        checks = json.loads((result/'checks.json').read_text(encoding='utf-8'))
        checks.update(offline_audio_retry=4, offline_lookups=0, audio_tamper_rejected=True,
                      decoded_audio=measurements)
        (result/'checks.json').write_text(json.dumps(checks,indent=2)+'\n',encoding='utf-8')
    print((result/'checks.json').read_text(encoding='utf-8'))
