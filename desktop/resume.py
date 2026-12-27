"""Pause with the real queue, exit, age the files, rotate URLs, then resume in a fresh JVM."""
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import subprocess as sp
import tempfile
import threading
import time
from build import OUT, ROOT

SYSTEM = 'windows' if os.name == 'nt' else 'linux'
APP = OUT / SYSTEM / 'YouKach'
MIB = 1024**2
# Append a legal MP4 free atom. The payload is deterministic but is not all zeroes.
VIDEO = ((ROOT/'app/src/debug/assets/check.mp4').read_bytes() + (16*MIB+8).to_bytes(4, 'big')
         + b'free' + bytes(range(256)) * (16*MIB//256))


class Clip(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        srv = self.server
        if self.path != srv.current:
            return self.send_error(403)
        header = self.headers.get('Range','')
        match = re.fullmatch(r'bytes=(\d+)-',header)
        if header and not match:
            return self.send_error(416)
        first = int(match[1]) if match else 0
        start = first if srv.ranges else 0
        srv.starts.append((first,start))
        self.send_response(206 if start else 200)
        if start:
            self.send_header('Content-Range',f'bytes {start}-{len(VIDEO)-1}/{len(VIDEO)}')
        self.send_header('Content-Length', str(len(VIDEO)-start))
        self.send_header('Content-Type','video/mp4')
        self.end_headers()
        if self.path == '/old.mp4':
            self.wfile.write(VIDEO[:8*MIB])
            # Wait for the app to stop yt-dlp. No timer-induced network interruption.
            self.connection.settimeout(60)
            try:
                self.connection.recv(1)
            except ConnectionResetError:
                # A stopped client can send RST on Windows instead of a graceful FIN.
                pass
        else:
            self.wfile.write(VIDEO[start:])


def run(hours, ranges):
    with tempfile.TemporaryDirectory() as folder, ThreadingHTTPServer(('127.0.0.1',0),Clip) as server:
        root = Path(folder)
        server.starts = []
        server.ranges = ranges
        worker = threading.Thread(target=server.serve_forever,daemon=True)
        worker.start()
        def execute(phase, path, clip_id='clip'):
            server.current = path
            url = f'http://127.0.0.1:{server.server_port}{path}'
            fmt = dict(format_id='v', url=url, ext='mp4', acodec='aac', vcodec='h264',
                       width=320,height=180, filesize=len(VIDEO))
            (root/'info.json').write_text(json.dumps(dict(id=clip_id,title='Resume',webpage_url=url,
                extractor='generic',extractor_key='Generic',formats=[fmt])))
            java = APP / ('runtime/bin/java.exe' if os.name=='nt' else 'runtime/bin/java')
            sp.run([str(java),'-Xmx256m','-cp',os.pathsep.join([str(OUT/'probe.jar'),'lib/*']),
                'ru.youkach.app.ResumeProbeKt',folder,phase],cwd=APP,timeout=135,check=True)
        try:
            execute('pause','/old.mp4')
            part, = root.glob('.youkach-*/clip.mp4.part')
            partial = part.stat().st_size
            assert 0 < partial < len(VIDEO)
            before = part.read_bytes()
            assert before == VIDEO[:partial]
            past = time.time() - hours*3600
            for file in root.rglob('*'):
                if file.is_file():
                    os.utime(file, (past,past))
            assert part.stat().st_mtime <= past + 1
            if hours == 72:
                execute('changed','/changed.mp4','changed')
                assert part.read_bytes()==before and len(server.starts)==1
            execute('resume','/fresh.mp4')
        finally:
            server.shutdown()
            worker.join()
        assert server.starts==[(0,0),(partial,partial if ranges else 0)],server.starts
        out, = root.glob('*.mp4')
        sha = hashlib.sha256(out.read_bytes()).hexdigest()
        assert sha == hashlib.sha256(VIDEO).hexdigest()
        return dict(age_hours=hours,server_range=ranges,paused_bytes=partial,
                    requested_offset=server.starts[1][0],actual_offset=server.starts[1][1],
                    changed_source_rejected=True if hours==72 else None,bytes=len(VIDEO),sha256=sha,verified=True)


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('Assertions required')
    print(json.dumps(dict(system=SYSTEM,cases=[run(48,True),run(72,True),run(72,False)]),indent=2))
