"""A real queue pause above the 4 GiB boundary followed by a new JVM and a rotated 8K URL."""
from http.server import ThreadingHTTPServer
import hashlib
import json
import math
import os
from pathlib import Path
import shutil
import subprocess as sp
import tempfile
import threading
import time
from large import MIB, FOUR_GIB, digest, seed_video, stream, Origin, OUT


class Source(Origin):
    def do_GET(self):
        if self.path != self.server.current:
            return self.send_error(403)
        self.path = '/case.mp4'
        super().do_GET()
        if self.server.current == '/old.mp4':
            self.connection.settimeout(45)
            try:
                self.connection.recv(1)
            except OSError:
                pass


def check():
    system = 'windows' if os.name == 'nt' else 'linux'
    app = OUT / system / 'YouKach'
    os.environ['PATH'] = str(app/'bin') + os.pathsep + os.environ['PATH']
    with tempfile.TemporaryDirectory() as tmp, ThreadingHTTPServer(('127.0.0.1',0),Source) as server:
        root = Path(tmp)
        server.seed = seed_video(root)
        server.repeats = math.ceil((FOUR_GIB + 128*MIB)/server.seed.stat().st_size)+1
        expected,server.length = digest(stream(server.seed,server.repeats))
        server.starts = []
        if shutil.disk_usage(root).free < server.length + 768*MIB:
            raise OSError('Not enough temporary space')
        worker = threading.Thread(target=server.serve_forever,daemon=True)
        worker.start()
        def execute(phase, media):
            server.current = media
            url = f'http://127.0.0.1:{server.server_port}{media}'
            fmt = dict(format_id='v', url=url, ext='mp4', acodec='none', vcodec='h264',
                       width=7680,height=4320, filesize=server.length)
            (root/'info.json').write_text(json.dumps(dict(id='stable',title='Resume',webpage_url=url,
                extractor='generic',extractor_key='Generic',formats=[fmt])))
            java = app / ('runtime/bin/java.exe' if os.name=='nt' else 'runtime/bin/java')
            sp.run([str(java),'-Xmx256m','-cp',os.pathsep.join([str(OUT/'probe.jar'),'lib/*']),
                'ru.youkach.app.ResumeProbeKt',tmp,phase,str(FOUR_GIB)],cwd=app,timeout=1400,check=True)
        try:
            server.cut = FOUR_GIB + 32*MIB
            execute('pause','/old.mp4')
            part, = root.glob('.youkach-*/clip.mp4.part')
            partial = part.stat().st_size
            assert FOUR_GIB < partial <= server.cut < server.length and server.starts==[0]
            past = time.time() - 72*3600
            for file in root.rglob('*'):
                if file.is_file():
                    os.utime(file,(past,past))
            assert part.stat().st_mtime <= past + 1
            server.cut = server.length
            execute('resume','/fresh.mp4')
        finally:
            server.shutdown()
            worker.join()
        assert server.starts==[0,partial],server.starts
        out=root/'Resume.mp4'
        with out.open('rb') as binary:
            actual = hashlib.file_digest(binary,'sha256').hexdigest()
        assert actual==expected and out.stat().st_size==server.length
        resolution = sp.check_output(['ffprobe','-v','error','-select_streams','v:0','-show_entries',
              'stream=width,height','-of','csv=p=0:s=x',str(out)],text=True,timeout=120).strip()
        assert resolution=='7680x4320'
        return dict(system=system,age_hours=72,paused_bytes=partial,actual_offset=server.starts[1],
                    bytes=server.length,sha256=actual,resolution=resolution,verified=True)


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('Assertions required')
    print(json.dumps(check(),indent=2))
