"""Pause with the real queue, exit, age the files, rotate URLs, then resume in a fresh JVM."""
import argparse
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
FFMPEG = APP/'bin'/('ffmpeg.exe' if os.name=='nt' else 'ffmpeg')


def fixture(root, audio):
    seed = ROOT/'app/src/debug/assets/check.mp4'
    if audio:
        seed = root/'tone.m4a'
        sp.run([str(FFMPEG), '-nostdin', '-v', 'error', '-f', 'lavfi', '-i', 'sine=frequency=700:duration=2',
                '-c:a', 'aac', '-threads', '1', str(seed)], timeout=30, check=True)
    # Append a legal MP4 free atom. The payload is deterministic but is not all zeroes.
    return (seed.read_bytes() + (16*MIB+8).to_bytes(4, 'big')
            + b'free' + bytes(range(256)) * (16*MIB//256))


class Clip(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        srv = self.server
        data = srv.data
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
            self.send_header('Content-Range',f'bytes {start}-{len(data)-1}/{len(data)}')
        self.send_header('Content-Length', str(len(data)-start))
        self.send_header('Content-Type',srv.mime)
        self.end_headers()
        if self.path.startswith('/old.'):
            self.wfile.write(data[:8*MIB])
            # Wait for the app to stop yt-dlp. No timer-induced network interruption.
            self.connection.settimeout(60)
            try:
                self.connection.recv(1)
            except ConnectionResetError:
                # A stopped client can send RST on Windows instead of a graceful FIN.
                pass
        else:
            self.wfile.write(data[start:])


def run(hours, ranges, output='mp4'):
    with tempfile.TemporaryDirectory() as folder, ThreadingHTTPServer(('127.0.0.1',0),Clip) as server:
        root = Path(folder)
        audio = output != 'mp4'
        dest = root/'Аудио' if audio else root
        ext = 'm4a' if audio else 'mp4'
        server.data = data = fixture(root, audio)
        server.mime = 'audio/mp4' if audio else 'video/mp4'
        server.starts = []
        server.ranges = ranges
        worker = threading.Thread(target=server.serve_forever,daemon=True)
        worker.start()
        def execute(phase, path, clip_id='clip'):
            server.current = path
            url = f'http://127.0.0.1:{server.server_port}{path}'
            fmt = dict(format_id='a' if audio else 'v', url=url, ext=ext, acodec='aac',
                       vcodec='none' if audio else 'h264', filesize=len(data))
            if not audio:
                fmt.update(width=320,height=180)
            (root/'info.json').write_text(json.dumps(dict(id=clip_id,title='Resume',webpage_url=url,
                extractor='generic',extractor_key='Generic',formats=[fmt])))
            java = APP / ('runtime/bin/java.exe' if os.name=='nt' else 'runtime/bin/java')
            sp.run([str(java),'-Xmx256m','-Djava.io.tmpdir='+folder,'-cp',os.pathsep.join([str(OUT/'probe.jar'),'lib/*']),
                'ru.youkach.app.ResumeProbeKt',folder,phase,str(MIB),output],cwd=APP,timeout=135,check=True,
                env=dict(os.environ, TMPDIR=folder, TEMP=folder, TMP=folder))
            assert not any(root.glob('youkach-tool-*')) and not any(root.glob('_MEI*'))
        try:
            execute('pause','/old.'+ext)
            part, = dest.glob(f'.youkach-*/clip.{ext}.part')
            partial = part.stat().st_size
            assert 0 < partial < len(data)
            before = part.read_bytes()
            assert before == data[:partial]
            time.sleep(.15)
            assert part.read_bytes()==before, 'Writer still active after pause'
            past = time.time() - hours*3600
            for file in root.rglob('*'):
                if file.is_file():
                    os.utime(file, (past,past))
            assert part.stat().st_mtime <= past + 1
            if hours == 72:
                execute('changed','/changed.'+ext,'changed')
                assert part.read_bytes()==before and len(server.starts)==1
            execute('resume','/fresh.'+ext)
        finally:
            server.shutdown()
            worker.join()
        assert server.starts==[(0,0),(partial,partial if ranges else 0)],server.starts
        out, = dest.glob('*.'+output)
        expected = data
        if output=='mp3':
            # MP3 changes the bytes. Compare against a clean conversion of the local test tone.
            sp.run([str(FFMPEG), '-nostdin', '-v', 'error', '-i','tone.m4a', '-map', '0:a:0',
                    '-map_metadata','-1','-map_chapters','-1','-c:a','libmp3lame','-b:a','320k',
                    '-threads','1','reference.mp3'],cwd=root,timeout=30,check=True)
            expected = (root/'reference.mp3').read_bytes()
            assert not list(dest.glob('*.m4a'))
        sha = hashlib.sha256(out.read_bytes()).hexdigest()
        assert sha == hashlib.sha256(expected).hexdigest()
        return dict(media=output,age_hours=hours,server_range=ranges,paused_bytes=partial,
                    requested_offset=server.starts[1][0],actual_offset=server.starts[1][1],
                    changed_source_rejected=True if hours==72 else None,bytes=len(expected),sha256=sha,verified=True)


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('Assertions required')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--audio', action='store_true', help='Run 72 h M4A and MP3 scenarios using a synthetic tone')
    args = parser.parse_args()
    cases = [run(72,True,'m4a'),run(72,True,'mp3')] if args.audio else [run(48,True),run(72,True),run(72,False)]
    print(json.dumps(dict(system=SYSTEM,cases=cases),indent=2))
