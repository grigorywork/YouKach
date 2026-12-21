"""One-shot yt-dlp diagnostics against public test links. No media or signed links kept."""
from pathlib import Path
import json
import subprocess as sp
import sys
import time
import datetime

ROOT = Path(__file__).resolve().parents[1]
engine = ROOT / 'app/src/main/res/raw/ytdlp'

def probe(url):
    cmd = [sys.executable, str(engine), '--ignore-config', '--no-cache-dir',
           '--no-warnings', '--no-playlist', '--retries', '0', '--extractor-retries', '0',
           '--socket-timeout', '12', '--skip-download', '--dump-single-json', url]
    start = time.monotonic()
    try:
        process = sp.run(cmd, capture_output=True, timeout=50)
    except sp.TimeoutExpired:
        return {'result': 'timeout'}
    result = {'seconds': round(time.monotonic()-start, 2)}
    if process.returncode == 0:
        item = json.loads(process.stdout)
        result.update(result='metadata', formats=len(item.get('formats', [])),
                      width=item.get('width'), height=item.get('height'))
    else:
        text = process.stderr.lower()
        reason = next((token for token in ['403', '429', '404', 'sign in', 'login', 'timeout', 'certificate', 'network', 'unavailable'] if token.encode() in text), 'other')
        result.update(result='error', reason=reason)
    return result

if __name__ == '__main__':
    report = {'utc':datetime.datetime.now(datetime.timezone.utc).isoformat(), 'client':'Linux, yt-dlp, metadata only'}
    report['youtube'] = probe('https://www.youtube.com/watch?v=BaW_jenozKc')
    report['instagram'] = probe('https://www.instagram.com/reel/CDUMkliABpa/')
    print(json.dumps(report,indent=2))
