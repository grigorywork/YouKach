"""Generate a local 8K stream, interrupt it above 4 GiB, resume and decode it.

No remote URL or account is accepted. Only the small generated seed and the
destination need storage. The origin regenerates identical fragmented MP4 bytes.
"""
import argparse
import hashlib
from http.server import BaseHTTPRequestHandler, HTTPServer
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

ENGINE = Path(__file__).resolve().parents[1] / 'app/src/main/res/raw/ytdlp'

MIB = 1024**2
FOUR_GIB = 4096 * MIB
FPS = 24


def seed_video(directory):
    seed = directory / 'seed.mp4'
    sp.run(['ffmpeg', '-v', 'error', '-nostdin', '-f', 'lavfi',
            '-i', f'testsrc2=size=7680x4320:rate={FPS}:duration=1',
            '-c:v', 'libx264', '-threads', '2', '-preset', 'ultrafast',
            '-pix_fmt', 'yuv420p', '-crf', '15', '-g', str(FPS), '-an', str(seed)],
           timeout=150, check=True)
    return seed


def stream(seed, repeats):
    cmd = ['ffmpeg', '-nostdin', '-v', 'error', '-stream_loop', str(repeats - 1),
           '-i', str(seed), '-map', '0:v:0', '-c', 'copy', '-movflags',
           'frag_keyframe+empty_moov+default_base_moof+skip_trailer', '-f', 'mp4', 'pipe:1']
    with sp.Popen(cmd, stdout=sp.PIPE, stderr=sp.DEVNULL) as process:
        try:
            while chunk := process.stdout.read(MIB):
                yield chunk
            if process.wait(timeout=20):
                raise RuntimeError('Fixture generation failed')
        finally:
            if process.poll() is None:
                process.terminate()


def digest(chunks):
    h = hashlib.sha256()
    size = 0
    for b in chunks:
        h.update(b)
        size += len(b)
    return h.hexdigest(), size


class Origin(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        if self.path != '/case.mp4':
            self.send_error(404)
            return
        src = self.server
        size = src.length
        header = self.headers.get('Range', '')
        match = re.fullmatch(r'bytes=(\d+)-(\d*)', header)
        if header and not match:
            self.send_error(416)
            return
        start = int(match[1]) if match else 0
        stop = min(size, int(match[2]) + 1) if match and match[2] else size
        if start >= stop:
            self.send_error(416)
            return
        self.send_response(206 if match else 200)
        if match:
            self.send_header('Content-Range', f'bytes {start}-{stop - 1}/{size}')
        self.send_header('Content-Type', 'video/mp4')
        self.send_header('Content-Length', str(stop - start))
        self.send_header('Accept-Ranges', 'bytes')
        self.end_headers()
        if self.command == 'HEAD':
            return
        src.starts.append(start)
        pos = 0
        end = min(stop, src.cut)
        payload = stream(src.seed, src.repeats)
        try:
            for chunk in payload:
                limit = pos + len(chunk)
                if limit > start:
                    self.wfile.write(chunk[max(start - pos, 0):end - pos])
                pos = limit
                if pos >= end:
                    break
        except (BrokenPipeError, ConnectionResetError):
            pass
        finally:
            payload.close()

    do_HEAD = do_GET


def transfer(src, dest):
    url = f'http://127.0.0.1:{src.server_port}/case.mp4'
    fmt = dict(format_id='8k', url=url, ext='mp4', width=7680, height=4320,
               vcodec='h264', acodec='none', filesize=src.length)
    meta = dest / 'local.json'
    meta.write_text(json.dumps(dict(id='local', title='8K test', extractor='generic',
                                    extractor_key='Generic', webpage_url=url, formats=[fmt])))
    cmd = [sys.executable, str(ENGINE), '--ignore-config', '--no-cache-dir', '--no-plugin-dirs',
           '--proxy', '', '--use-extractors', 'generic', '--no-playlist', '--retries', '0',
           '--socket-timeout', '120', '--continue', '--no-simulate', '--no-progress',
           '--load-info-json', str(meta), '-f', 'bv*', '-o', 'clip.%(ext)s']
    return sp.run(cmd, cwd=dest, capture_output=True, timeout=900)


def run(large):
    target = FOUR_GIB + 128 * MIB if large else 40 * MIB
    with tempfile.TemporaryDirectory() as temp, HTTPServer(('127.0.0.1', 0), Origin) as src:
        dest = Path(temp)
        src.seed = seed_video(dest)
        src.repeats = math.ceil(target / src.seed.stat().st_size) + 1
        expected, src.length = digest(stream(src.seed, src.repeats))
        if shutil.disk_usage(dest).free < src.length + 1536 * MIB:
            raise OSError('Insufficient temporary space with 1.5 GiB reserve')
        cut = FOUR_GIB + 17 * MIB + 153 if large else src.length // 2 + 17
        assert cut < src.length
        src.cut = cut
        src.starts = []
        output = dest / 'clip.mp4'
        part = dest / 'clip.mp4.part'
        worker = threading.Thread(target=src.serve_forever, daemon=True)
        worker.start()
        begin = time.monotonic()
        try:
            first = transfer(src, dest)
            assert first.returncode and not output.exists() and part.is_file(), first.stderr[-240:]
            partial = part.stat().st_size
            assert partial == cut and src.starts == [0], (cut, partial, src.starts)
            src.cut = src.length
            retry = transfer(src, dest)
            assert retry.returncode == 0 and not part.exists() and output.is_file(), retry.stderr[-240:]
            assert src.starts == [0, partial], src.starts
        finally:
            src.shutdown()
            worker.join()
        seconds = round(time.monotonic() - begin, 3)
        with output.open('rb') as result:
            actual, length = digest(iter(lambda: result.read(MIB), b''))
        assert length == src.length and actual == expected
        probe = json.loads(sp.check_output(['ffprobe', '-v', 'error', '-show_entries',
            'stream=codec_name,width,height,codec_type', '-of', 'json', str(output)], timeout=120))
        video, = probe['streams']
        assert video['width'] == 7680 and video['height'] == 4320 and video['codec_name'] == 'h264'
        # Full pass, not just validation of the first sync frame or MP4 header.
        progress = sp.check_output(['ffmpeg', '-nostdin', '-v', 'error', '-xerror', '-threads', '2',
            '-i', str(output), '-map', '0:v:0', '-an', '-fps_mode', 'passthrough',
            '-progress', 'pipe:1', '-nostats', '-f', 'null', '-'], timeout=3600, text=True)
        frames = int(re.findall(r'^frame=(\d+)$', progress, re.M)[-1])
        assert frames == src.repeats * FPS
        return dict(network='loopback', source='synthetic repeated testsrc2, silent', video=video,
                    bytes=length, interrupted_at=cut, offsets=src.starts, incomplete_published=False,
                    sha256=actual, identical=True, decoded_frames=frames,
                    expected_frames=src.repeats * FPS, transfer_seconds=seconds)


if __name__ == '__main__':
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument('--large', action='store_true', help='Download over 4 GiB. Requires about 6 GiB free.')
    print(json.dumps(run(args.parse_args().large), indent=2))
