"""Optional checks of bounded, direct, explicitly video-only public test tracks.

Reject oversized tracks, manifests, DRM, audio, account requirements and live streams.
Temporary clips are deleted after inspection. Do not log media URLs, titles, IDs or captions.
"""
import json
from pathlib import Path
import subprocess as sp
import sys
import tempfile
from platform_checks import ENGINE, ROOT, FIXTURES, cases, failure


def sample(url):
    options = [sys.executable, str(ENGINE), '--ignore-config', '--no-plugin-dirs', '--no-cache-dir',
               '--no-playlist', '--use-extractors', 'default,-generic', '--no-warnings', '--socket-timeout',
               '8', '--retries', '0', '--extractor-retries', '0', '--playlist-end', '1',
               '-f', 'worstvideo[acodec=none][protocol=https][filesize<?12M]']
    meta = sp.run([*options, '--skip-download', '--dump-json', '--', url], capture_output=True, timeout=40)
    if meta.returncode:
        return {'result': 'no_bounded_silent_format' if b'format is not available' in meta.stderr else failure(meta.stderr)}
    info = json.loads(meta.stdout)
    if info.get('acodec') != 'none' or info.get('is_live') or info.get('has_drm') or not (
            0 < (info.get('filesize') or 1) <= 12*1024*1024 and info['url'].startswith('https://')):
        return {'result':'skipped'}
    with tempfile.TemporaryDirectory(dir=ROOT/'.gradle') as folder:
        folder = Path(folder)
        payload = folder/'meta.json'
        payload.write_bytes(meta.stdout)
        job = sp.run([*options, '--max-filesize', '12M', '--load-info-json', str(payload), '-o',
                      str(folder/'sample.%(ext)s')], capture_output=True, timeout=65)
        if job.returncode:
            return {'result': failure(job.stderr)}
        files=list(folder.glob('sample.*'))
        if len(files)!=1 or files[0].suffix=='.part' or files[0].stat().st_size>12*1024*1024:
            return {'result':'not_saved_within_limit'}
        video, = files
        decoded=sp.run(['ffprobe','-v','error','-protocol_whitelist','file','-show_entries','stream=codec_type','-of','json',str(video)],
                       capture_output=True,timeout=10)
        if decoded.returncode or [r['codec_type'] for r in json.loads(decoded.stdout)['streams']] != ['video']:
            return {'result':'invalid_video'}
        # Check actual frame decoding as well as container metadata. Limit work on untrusted files.
        frame = sp.run(['ffmpeg', '-v', 'error', '-nostdin', '-xerror', '-protocol_whitelist', 'file',
                        '-threads', '1', '-i', str(video), '-map', '0:v:0', '-an', '-frames:v', '1',
                        '-f', 'framemd5', 'pipe:1'], capture_output=True, timeout=15)
        if frame.returncode or not any(line.startswith(b'0,') for line in frame.stdout.splitlines()):
            return {'result': 'frame_decode_failed'}
        return {'result': 'verified_video_only', 'bytes': video.stat().st_size, 'firstFrameDecoded': True}


if __name__ == '__main__':
    examples = cases()
    report = {}
    for number in [10,14]:
        _, platform, address, _ = FIXTURES.read_text().splitlines()[number-1].split('\t')
        try:
            report[platform+' #'+str(number)] = sample(address)
        except sp.TimeoutExpired:
            report[platform+' #'+str(number)] = {'result':'timeout'}
    for platform, kind in [('Instagram','video'), ('Mail.ru','video'), ('TikTok','video_share'),
                           ('Яндекс Диск','video_disk360')]:
        try:
            report[platform] = sample(examples[platform][kind][1])
        except sp.TimeoutExpired:
            report[platform] = {'result':'timeout'}
    print(json.dumps(report,indent=2,ensure_ascii=False))
