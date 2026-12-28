"""Test actual yt-dlp archive with synthetic media. No external traffic or account."""
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
import subprocess as sp
import tempfile
import threading
import hashlib
import re
from pathlib import Path
import json
import sys
import time
from timed_audit import ROOT

ASSETS = ROOT / 'app/src/debug/assets'
ENGINE = ROOT / 'app/src/main/res/raw/ytdlp'

class TrackHandler(BaseHTTPRequestHandler):
    def log_message(self,*args): pass
    def do_GET(self):
        if self.path not in ('/check.m4a','/check.mp4','/partial.mp4','/check.mp3'):
            self.send_error(404)
            return
        partial = self.path == '/partial.mp4'
        if self.path == '/check.mp3':
            data = sp.check_output(['ffmpeg','-nostdin','-v','error','-i',str(ASSETS/'check.m4a'),
                                    '-f','mp3','pipe:1'],timeout=10)
        else:
            data = (ASSETS / ('check.mp4' if partial else self.path[1:])).read_bytes()
        self.send_response(200)
        self.send_header('Content-Type','audio/mpeg' if self.path.endswith('mp3') else 'audio/mp4' if self.path.endswith('m4a') else 'video/mp4')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data[:160] if partial else data)

def execute(case, base, work):
    video_path = {'missing':'/missing.mp4','truncated':'/partial.mp4'}.get(case,'/check.mp4')
    video = dict(format_id='v', url=base+video_path, ext='mp4', vcodec='avc1',
                 acodec='none', height=180)
    audio = dict(format_id='a',url=base+'/check.m4a',ext='m4a', vcodec='none',acodec='mp4a')
    container = 'mkv' if case == 'mp3' else 'mp4'
    if case == 'mp3':
        video.update(format_id='html5-video-high')
        audio.update(format_id='html5-audio-high',url=base+'/check.mp3',ext='mp3',acodec='mp3')
    tracks = [video] if case=='silent' else [audio,video]
    info = dict(id='qa',title='Тест 📹',extractor='generic',extractor_key='Generic',
                webpage_url=base,formats=tracks)
    src = work / 'metadata.json'
    src.write_text(json.dumps(info))
    selector = video['format_id'] if case=='silent' else video['format_id']+'+'+audio['format_id']
    cmd = [sys.executable, str(ENGINE), '--ignore-config','--no-cache-dir',
           '--no-plugin-dirs', '--no-remote-components', '--load-info-json',
           str(src), '--no-playlist','--no-warnings','--retries','0','--socket-timeout','4',
           '--no-simulate','--progress','--match-filter','!is_live','--merge-output-format',container,
           '--abort-on-unavailable-fragments','--concurrent-fragments','4','-f',selector,
           '-o',str(work/'clip.%(ext)s')]
    templates=(ROOT/'app/src/main/java/ru/youkach/app/DownloadProgress.kt').read_text()
    progress=re.search(r'const val BYTES = "([^"]+)"',templates).group(1)
    cmd.extend(['--newline','--progress-template',progress])
    start=time.monotonic()
    process=sp.run(cmd, capture_output=True, timeout=40)
    elapsed=round(time.monotonic()-start,3)
    output=work/f'clip.{container}'
    if case in ('missing','truncated'):
        assert process.returncode!=0 and not output.exists(), f'{case} published an incomplete file'
        return dict(case=case, rejected=True, seconds=elapsed)
    if process.returncode:
        raise RuntimeError(process.stderr.decode(errors='replace')[-240:])
    types=sp.check_output(['ffprobe','-v','error','-show_entries','stream=codec_type',
                           '-of','csv=p=0',str(output)],text=True,timeout=10).split()
    assert sorted(types) == (['video'] if case=='silent' else ['audio','video']), types
    sp.run(['ffmpeg','-nostdin','-v','error','-xerror','-i',str(output),'-f','null','-'],
           check=True,timeout=20)
    if case=='silent':
        assert output.read_bytes()==(ASSETS/'check.mp4').read_bytes()
    entries=[line.strip().split('|') for line in (process.stdout+process.stderr).decode(errors='replace').splitlines()
             if line.strip().startswith('YKBYTES|')]
    assert entries and all(len(e)==7 and (e[6] in ('NA','None') or e[6].isdigit()) for e in entries),entries
    speeds=[int(e[6]) for e in entries if e[1]=='downloading' and e[6].isdigit() and int(e[6])>0]
    assert speeds, 'No speed samples from the embedded extractor'
    return dict(case=case,streams=types,bytes=output.stat().st_size,seconds=elapsed,speedSamples=len(speeds))

def exercise(case):
    with ThreadingHTTPServer(('127.0.0.1',0),TrackHandler) as server:
        worker=threading.Thread(target=server.serve_forever,args=(.05,),daemon=True)
        worker.start()
        try:
            with tempfile.TemporaryDirectory(dir=ROOT/'.gradle') as tmp:
                return execute(case, f'http://127.0.0.1:{server.server_port}',Path(tmp))
        finally:
            server.shutdown()
            worker.join()

CASES=('merged','mp3','silent','missing','truncated')
if __name__=='__main__':
    assert hashlib.sha256(ENGINE.read_bytes()).hexdigest()=='64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf'
    print(json.dumps([exercise(case) for case in CASES],indent=2))
