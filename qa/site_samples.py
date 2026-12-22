"""Small test downloads from public yt-dlp examples. Discard media, URLs, and headers."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
from video_sites import ENGINE, FIXTURES, ROOT

def sample(url, directory):
    base = [sys.executable, str(ENGINE), '--ignore-config', '--no-cache-dir', '--no-playlist',
            '--no-warnings', '--socket-timeout', '12', '--retries', '0', '--extractor-retries', '0']
    try:
        job = subprocess.run(base + ['--skip-download', '--dump-single-json', url],
                             capture_output=True, timeout=50)
        if job.returncode:
            return dict(result='metadata unavailable')
        info = json.loads(job.stdout)
        # Keep only non-sensitive properties for reproducing quality selection in unit tests.
        keys = ('format_id', 'ext', 'acodec', 'vcodec', 'width', 'height', 'protocol', 'has_drm')
        formats = [{k: f[k] for k in keys if k in f} for f in info.get('formats', [])]
        metadata = directory / 'metadata.json'
        metadata.write_bytes(job.stdout)
        job = subprocess.run(base + ['--load-info-json', str(metadata), '--test',
                             '-f', 'b[ext=mp4]/bv[ext=mp4]/b/bv', '--no-simulate',
                             '-o', str(directory / 'clip.%(ext)s')], capture_output=True, timeout=80)
        clips = list(directory.glob('clip.*'))
        size = sum(f.stat().st_size for f in clips if f.suffix in ('.mp4','.mkv','.webm','.mov'))
        return dict(formats=formats, result='sample' if job.returncode==0 and size>0 else 'no sample', bytes=size)
    except subprocess.TimeoutExpired:
        return dict(result='timeout')


if __name__ == '__main__':
    results = {}
    for line in FIXTURES.read_text().splitlines():
        key, _, canonical, _ = line.split('\t')
        if key in ['Odnoklassniki', 'MailRu', 'Instagram'] and key not in results:
            with tempfile.TemporaryDirectory(dir=ROOT/'.gradle') as tmp:
                results[key] = sample(canonical, Path(tmp))
    print(json.dumps(results, indent=2))
