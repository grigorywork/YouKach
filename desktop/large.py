"""Check the real desktop process pipeline across an interruption at a 64-bit offset."""
import argparse
from http.server import HTTPServer
import json
import math
import os
from pathlib import Path
import re
import shutil
import subprocess as sp
import sys
import tempfile
import threading
import time
from build import ROOT, OUT

sys.path.insert(0,str(ROOT / 'qa'))
from hard_video import MIB, FOUR_GIB, FPS, digest, seed_video, stream, Origin


class Once(Origin):
    def do_GET(self):
        if self.headers.get('Range'):
            self.server.cut = self.server.length
        super().do_GET()


def check(large):
    os_id = 'windows' if os.name == 'nt' else 'linux'
    app = OUT / os_id / 'YouKach'
    os.environ['PATH'] = str(app/'bin') + os.pathsep + os.environ['PATH']
    with tempfile.TemporaryDirectory() as tmp, HTTPServer(('127.0.0.1',0),Once) as server:
        dest=Path(tmp)
        server.seed = seed_video(dest)
        size = FOUR_GIB + 128*MIB if large else 40*MIB
        server.repeats = math.ceil(size/server.seed.stat().st_size)+1
        expected, server.length = digest(stream(server.seed,server.repeats))
        if shutil.disk_usage(dest).free < server.length + 1024*MIB:
            raise OSError('Not enough temporary space for 8K')
        cut = FOUR_GIB + 17*MIB + 153 if large else server.length//2 + 17
        server.starts = []
        server.cut = cut
        url = f'http://127.0.0.1:{server.server_port}/case.mp4'
        fmt = dict(format_id='8k', url=url, ext='mp4', width=7680, height=4320,
                   vcodec='h264', acodec='none', filesize=server.length)
        (dest/'sample.json').write_text(json.dumps(dict(id='sample',title='8K',extractor='generic',
            extractor_key='Generic',webpage_url=url,formats=[fmt])))
        start=time.monotonic()
        worker = threading.Thread(target=server.serve_forever,daemon=True)
        worker.start()
        try:
            java = app / ('runtime/bin/java.exe' if os.name=='nt' else 'runtime/bin/java')
            sp.run([str(java),'-Xmx384m','-cp',os.pathsep.join([str(OUT/'probe.jar'),'lib/*']),
                    'ru.youkach.app.LargeKt',tmp,str(server.length)],cwd=app,timeout=900,check=True)
        finally:
            server.shutdown()
            worker.join()
        assert len(server.starts)==2 and server.starts[0]==0 and 0 <= cut-server.starts[1] < 16*MIB,(cut,server.starts)
        assert server.starts[1] > (FOUR_GIB if large else 0)
        file=dest/'8K.mp4'
        with file.open('rb') as binary:
            actual,length=digest(iter(lambda:binary.read(MIB),b''))
        assert actual==expected and length==server.length
        info=json.loads(sp.check_output(['ffprobe','-v','error','-select_streams','v:0','-show_entries',
                'stream=width,height','-of','json',str(file)],timeout=120))['streams'][0]
        assert info=={'width':7680,'height':4320}
        progress=sp.check_output(['ffmpeg','-nostdin','-v','error','-xerror','-threads','2','-i',str(file),
            '-an','-fps_mode','passthrough','-progress','pipe:1','-nostats','-f','null','-'],timeout=3600,text=True)
        frames=int(re.findall(r'^frame=(\d+)$',progress,re.M)[-1])
        assert frames==server.repeats*FPS
        return dict(system=os_id,bytes=length,interrupted_at=cut,resume_offset=server.starts[1],hash_verified=True,sha256=actual,
            video=info,frames=frames,progress=json.loads((dest/'progress.json').read_text(encoding='utf-8')),
            seconds=round(time.monotonic()-start,2))


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--large', action='store_true')
    if not __debug__:
        raise RuntimeError('Assertions must be enabled')
    print(json.dumps(check(parser.parse_args().large),indent=2))
