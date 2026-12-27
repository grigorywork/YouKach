"""Check the scale and invariants of a completed Android load-test suite."""
import json
from pathlib import Path
import sys


def verify(folder):
    def case(name):
        return json.loads((folder / f'{name}.json').read_text())

    gib = 1 << 30
    for name, size, page in [('100k', 100_000, 129), ('1m', 1_000_000, 4097), ('1m-512', 1_000_000, 512)]:
        queue = case(name)
        assert queue['rows'] == size and queue['batch'] == page
        assert queue['duplicates'] == size // 8 and queue['discarded'] == size // 32 + size // 64
        assert queue['unique'] == size - queue['duplicates'] - queue['discarded']
        assert queue['order_verified'] and not queue['repeat_insertions']
        progress = queue['progress']
        assert progress['quality'] == 4320 and progress['bytes'] == 9_800_000_000
        assert progress['monotonic'] and progress['merging'] and progress['samples'] > 9000
    for name, size in [('stream-100k', 100_000), ('stream-1m', 1_000_000)]:
        stream = case(name)
        feed, disk = stream['catalog'], stream['sparse_copy']
        assert feed['rows'] == size * 6 // 5 and feed['unique'] == size and feed['order_verified']
        assert 0 < feed['max_batch'] <= 512
        assert disk['synthetic_disk_full_at'] > 4 * gib and disk['retry_bytes'] > 5 * gib
        assert disk['rollbacks'] == disk['publications'] == 1 and not disk['partial_published']

    batch = case('batch')
    assert batch['rows'] == 11000 and batch['stopped_after'] == 3700
    assert batch['ordered'] and batch['download_archive_reused']
    assert batch['requests'] == batch['unique'] == batch['hashes_verified'] == 10000
    assert not batch['repeated_requests'] and not batch['partial_files'] and batch['decoded_samples'] == 4

    large = case('8k')
    assert large['network'] == 'loopback' and large['identical'] and not large['incomplete_published']
    assert large['bytes'] > large['interrupted_at'] > 4 * gib
    assert large['offsets'] == [0, large['interrupted_at']]
    assert large['expected_frames'] == large['decoded_frames'] > 0
    assert (large['video']['width'], large['video']['height']) == (7680, 4320)

    codecs = case('codecs')['cases']
    for name in ('h264', 'hevc', 'vp9', 'av1'):
        item = codecs[name]
        streams = {s['codec_type']: s for s in item['streams']}
        assert item['decoded_frames'] == 8 and streams['video']['codec_name'] == name
        assert (streams['video']['width'], streams['video']['height']) == (7680, 4320)
        assert streams['audio']['codec_name'] == ('opus' if name == 'vp9' else 'aac')

    db = case('android-db')
    assert db['check'] == 'PASS' and db['api'] >= 26 and db['rows'] == 50_000
    assert db['remaining'] == 37_500 and db['deleted'] == 12_500
    assert db['recovered_as_interrupted'] == 20_000 and db['first_file_bytes'] > 5 * gib
    return {'checks': 9, 'status': 'PASS', 'rows_in_catalog': feed['rows'],
            'unique_downloads': batch['unique'], 'sqlite_rows': db['rows'], 'video_bytes': large['bytes']}


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('Python assertions must be enabled')
    path = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parents[1] / 'verification/motion-1.0.2/stress'
    print(json.dumps(verify(path), indent=2))
