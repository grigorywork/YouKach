"""Many real loopback MP4 transfers with an interrupted and restarted playlist.

Stress the bundled archive independently of Android UI and SQLite. A small,
valid ISO BMFF free box tags each synthetic test clip with a distinct ID.
"""
import argparse
from hashlib import sha256
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
from pathlib import Path
import re
import shutil
import struct
import subprocess as sp
import sys
import tempfile
import threading
import time

from engine_check import ASSETS, ENGINE

SEED = (ASSETS / 'check.mp4').read_bytes()


def clip(number):
    return SEED + struct.pack('>I4sQ', 16, b'free', number)


class ClipServer(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        found = re.fullmatch(r'/(\d{7})\.mp4', self.path)
        if not found or int(found[1]) >= self.server.count:
            self.send_error(404)
            return
        number = int(found[1])
        payload = clip(number)
        self.send_response(200)
        self.send_header('Content-Type', 'video/mp4')
        self.send_header('Content-Length', str(len(payload)))
        self.end_headers()
        if self.command == 'GET':
            self.server.order.append(number)
            self.wfile.write(payload)

    do_HEAD = do_GET


def playlist(path, port, count):
    root = f'http://127.0.0.1:{port}'
    common = dict(extractor='generic', extractor_key='Generic')
    rows = []
    for i in range(count):
        name = f'{i:07d}'
        url = root + '/' + name + '.mp4'
        fmt = dict(format_id='v', url=url, ext='mp4', width=320, height=180,
                   vcodec='h264', acodec='none', filesize=len(SEED) + 16)
        rows.append(dict(id=name, title='Fixture ' + name, webpage_url=url, formats=[fmt], **common))
        if i % 10 == 0:
            rows.append(rows[-1])
    path.write_text(json.dumps(dict(_type='playlist', id='local', title='Playlist',
        webpage_url=root, entries=rows, **common)))
    return len(rows)


def run(count):
    if not 10 <= count <= 100_000:
        raise ValueError('Choose between 10 and 100000 synthetic files')
    with tempfile.TemporaryDirectory() as temp, HTTPServer(('127.0.0.1', 0), ClipServer) as server:
        server.order = []
        server.count = count
        work = Path(temp)
        if shutil.disk_usage(work).free < (len(SEED) + 8192) * count + 1536 * 1024**2:
            raise OSError('Insufficient disk space with 1.5 GiB reserve')
        rows = playlist(work / 'batch.json', server.server_port, count)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        command = [sys.executable, str(ENGINE), '--ignore-config', '--no-cache-dir', '--no-plugin-dirs',
                   '--proxy', '', '--use-extractors', 'generic', '--yes-playlist', '--retries', '0',
                   '--no-clean-info-json', '--no-simulate', '--no-progress', '--quiet', '--socket-timeout', '10',
                   '--load-info-json', 'batch.json', '--download-archive', 'completed.txt',
                   '-f', 'bv*', '-o', '%(id)s.%(ext)s']
        interrupt = count * 37 // 100
        start = time.monotonic()
        try:
            first = sp.run([*command, '--max-downloads', str(interrupt)], cwd=work, capture_output=True, timeout=3600)
            assert first.returncode == 101, (first.returncode, first.stderr[-250:])
            assert server.order == list(range(interrupt)), (len(server.order), server.order[:8])
            retry = sp.run(command, cwd=work, capture_output=True, timeout=5400)
            assert retry.returncode == 0, retry.stderr[-250:]
        finally:
            server.shutdown()
            thread.join()
        seconds = round(time.monotonic() - start, 3)
        assert server.order == list(range(count))
        assert not list(work.glob('*.part')) and len(list(work.glob('*.mp4'))) == count
        for i in range(count):
            file = work / f'{i:07d}.mp4'
            assert sha256(file.read_bytes()).digest() == sha256(clip(i)).digest(), i
        for i in (0, interrupt - 1, interrupt, count - 1):
            sp.run(['ffmpeg', '-v', 'error', '-nostdin', '-xerror', '-threads', '1',
                    '-i', str(work / f'{i:07d}.mp4'), '-an', '-f', 'null', '-'],
                   check=True, timeout=15)
        return dict(network='loopback', source='synthetic silent MP4 with distinct IDs',
                    rows=rows, unique=count, stopped_after=interrupt, requests=len(server.order),
                    ordered=True, download_archive_reused=True, repeated_requests=0,
                    hashes_verified=count, decoded_samples=4, total_bytes=count * (len(SEED) + 16),
                    partial_files=0, transfer_seconds=seconds)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--count', type=int, default=100)
    print(json.dumps(run(parser.parse_args().count), indent=2))
