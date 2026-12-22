"""Check Android's URL fixtures with the bundled yt-dlp. Optional external metadata checks."""
import json
import subprocess
import sys
import time
from pathlib import Path
from datetime import datetime, timezone

ROOT = Path(__file__).resolve().parents[1]
ENGINE = ROOT / 'app/src/main/res/raw/ytdlp'
FIXTURES = ROOT / 'app/src/test/resources/video-sites.tsv'


def check_handlers():
    sys.path.insert(0, str(ENGINE))
    from yt_dlp.extractor import gen_extractor_classes
    handlers = list(gen_extractor_classes())
    report = {}
    for line in FIXTURES.read_text().splitlines():
        key, platform, url, _ = line.split('\t')
        selected = next(ie.ie_key() for ie in handlers if ie.suitable(url))
        assert key == selected, (key, selected, platform)
        report[key] = report.get(key, 0) + 1
    return report


def live(url):
    # No account data, signed media addresses or source pages in the report.
    cmd = [sys.executable, str(ENGINE), '--ignore-config', '--no-cache-dir', '--no-playlist',
           '--no-warnings', '--socket-timeout', '10', '--retries', '0', '--extractor-retries', '0',
           '--dump-single-json', '--skip-download', url]
    start = time.monotonic()
    try:
        job = subprocess.run(cmd, capture_output=True, timeout=55)
    except subprocess.TimeoutExpired:
        return {'result': 'timeout'}
    if job.returncode:
        reason = next((error for error in ('Tunnel connection failed: 403', 'HTTP Error 403', 'HTTP Error 404',
                       'HTTP Error 429', 'HTTP Error 502', 'HTTP Error 451', 'timed out', 'login', 'not available',
                       'Unsupported URL', 'Unable to extract') if error.lower().encode() in job.stderr.lower()), 'other')
        return {'result': 'error', 'reason': reason}
    info = json.loads(job.stdout)
    formats = info.get('formats') or []
    return {'result': 'metadata', 'formats': len(formats), 'seconds': round(time.monotonic()-start, 2),
            'video': sum(1 for f in formats if f.get('vcodec') != 'none' and not f.get('has_drm'))}


if __name__ == '__main__':
    data = {'utc': datetime.now(timezone.utc).isoformat(), 'dispatch': check_handlers()}
    if '--live' in sys.argv:
        examples = {}
        for line in FIXTURES.read_text().splitlines():
            key, _, canonical, _ = line.split('\t')
            examples.setdefault(key, canonical)
        data['external_metadata'] = {key: live(url) for key, url in examples.items()}
    print(json.dumps(data, ensure_ascii=False, indent=2))
