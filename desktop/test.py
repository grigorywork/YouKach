"""Run an offline end-to-end test of the built desktop code. The only server is loopback."""
import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import shutil
import subprocess as sp
import tempfile
import threading
from build import artifact, HERE, OUT, ROOT

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--rows', type=int, default=10000)
parser.add_argument('--headless', action='store_true')
parser.add_argument('--no-ui', action='store_true')
args = parser.parse_args()
platform = 'windows' if os.name == 'nt' else 'linux'
app = OUT / platform / 'YouKach'
seed = ROOT / 'app/src/debug/assets/check.mp4'
video = seed.read_bytes()


class Video(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        if self.path != '/video.mp4':
            return self.send_error(404)
        self.send_response(200)
        self.send_header('Content-Type','video/mp4')
        self.send_header('Content-Length', str(len(video)))
        self.end_headers()
        if self.command != 'HEAD':
            self.wfile.write(video)

    do_HEAD = do_GET


with tempfile.TemporaryDirectory() as tmp, ThreadingHTTPServer(('127.0.0.1',0),Video) as listener:
    dest = Path(tmp)
    url = f'http://127.0.0.1:{listener.server_port}/video.mp4'
    fmt = dict(url=url, format_id='v', vcodec='h264', acodec='none', ext='mp4', filesize=len(video),
               height=180, width=320, protocol='http')
    common = dict(extractor='generic', extractor_key='Generic', webpage_url=url)
    def clip(n):
        return dict(**common, id=f'qa{n:09d}', title=f'Локальный ролик {n}', duration=2, formats=[fmt])
    (dest/'list.json').write_text(json.dumps(dict(**common, _type='playlist', id='local',
        title='Тестовая подборка', entries=[clip(n) for n in (1,2,2,3)])))
    (dest/'clip.json').write_text(json.dumps(clip(0)))
    for i in range(1,4):
        (dest/f'{i}.json').write_text(json.dumps(clip(i)))
    shutil.copyfile(seed,dest/'seed.mp4')
    shutil.copyfile(ROOT/'app/src/test/resources/video-sites.tsv',dest/'cases.tsv')
    result = OUT / ('checks-' + platform)
    result.mkdir(exist_ok=True)
    thread = threading.Thread(target=listener.serve_forever,daemon=True)
    thread.start()
    try:
        shutil.copyfile(OUT/'youkach.jar',app/'lib/youkach.jar')
        java = app / ('runtime/bin/java.exe' if os.name=='nt' else 'runtime/bin/java')
        settings = ['--add-modules=javafx.controls']
        cp = [str(OUT/'probe.jar'), 'lib/*']
        if args.headless:
            settings.append('--patch-module=javafx.graphics=' + str(artifact('openjfx-monocle')))
            settings += ['-Dglass.platform=Monocle','-Dmonocle.platform=Headless','-Dprism.order=sw',
                         '-Dmonocle.screen.size=1280x920']
        sp.run([str(java),'-Xmx384m','-Dfile.encoding=UTF-8',*settings,'-cp',os.pathsep.join(cp),
            'ru.youkach.app.ProbeKt',tmp,str(result),str(args.rows),'off' if args.no_ui else 'ui'],
            cwd=app,timeout=3200 if args.rows >= 500000 else 850,check=True)
    finally:
        listener.shutdown()
        thread.join()
    print((result/'checks.json').read_text(encoding='utf-8'))
