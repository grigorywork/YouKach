"""Test actual yt-dlp archive with synthetic media. No external traffic or account."""
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
import subprocess as sp
import tempfile
import threading
import hashlib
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
        if self.path not in ('/check.m4a','/check.mp4','/partial.mp4'):
            self.send_error(404)
            return
        partial = self.path == '/partial.mp4'
        data = (ASSETS / ('check.mp4' if partial else self.path[1:])).read_bytes()
        self.send_response(200)
        self.send_header('Content-Type','audio/mp4' if self.path.endswith('m4a') else 'video/mp4')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data[:160] if partial else data)

def execute(case, base, work):
    video_path = {'missing':'/missing.mp4','truncated':'/partial.mp4'}.get(case,'/check.mp4')
    video = dict(format_id='v', url=base+video_path, ext='mp4', vcodec='avc1',
                 acodec='none', height=180)
    audio = dict(format_id='a',url=base+'/check.m4a',ext='m4a', vcodec='none',acodec='mp4a')
    tracks = [video] if case=='silent' else [audio,video]
    info = dict(id='qa',title='Тест 📹',extractor='generic',extractor_key='Generic',
                webpage_url=base,formats=tracks)
    src = work / 'metadata.json'
    src.write_text(json.dumps(info))
    selector = 'v' if case=='silent' else 'v+a'
    cmd = [sys.executable, str(ENGINE), '--ignore-config','--no-cache-dir','--load-info-json',
           str(src), '--no-playlist','--no-warnings','--retries','0','--socket-timeout','4',
           '--no-simulate','--progress','--match-filter','!is_live','--merge-output-format','mp4',
           '--abort-on-unavailable-fragments','--concurrent-fragments','4','-f',selector,
           '-o',str(work/'clip.%(ext)s')]
    start=time.monotonic()
    process=sp.run(cmd, capture_output=True, timeout=40)
    elapsed=round(time.monotonic()-start,3)
    output=work/'clip.mp4'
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
    return dict(case=case,streams=types,bytes=output.stat().st_size,seconds=elapsed)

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

CASES=('merged','silent','missing','truncated')
if __name__=='__main__':
    assert hashlib.sha256(ENGINE.read_bytes()).hexdigest()=='64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf'
    print(json.dumps([exercise(case) for case in CASES],indent=2))
