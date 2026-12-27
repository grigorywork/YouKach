"""Cross-check saved pause tests. This script reads reports, never device data or external sites."""
import hashlib
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]
FOLDER = ROOT/'verification/desktop-1.0.2/pause'


def read(name):
    return json.loads((FOLDER/f'{name}.json').read_text(encoding='utf-8'))


def verify_cases(platform):
    phone = platform == 'android'
    report = read('android-pause' if phone else platform)
    assert report['system']==platform
    cases = report['cases']
    assert [row['age_hours'] for row in cases] == ([48,72] if phone else [48,72,72])
    assert len({(row['sha256'],row['bytes']) for row in cases})==1
    for row in cases:
        assert row['verified'] and 0 < row['paused_bytes'] < row['bytes']
        assert len(row['sha256'])==64
        if not phone:
            assert row['requested_offset']==row['paused_bytes']
            if row['age_hours']==72:
                assert row['changed_source_rejected']
        if row.get('server_range',True):
            assert row['actual_offset']==row['paused_bytes']
        else:
            assert row['actual_offset']==0
    return cases[0]['sha256']


def verify(dist=None):
    if not __debug__:
        raise RuntimeError('Assertions required')
    assert verify_cases('windows')==verify_cases('linux')
    verify_cases('android')
    heavy = []
    for system,queue,rows in [('linux','linux-1m',1000000),('windows','windows-queue',100000)]:
        result = read(system+'-8k')
        assert result['system']==system and result['resolution']=='7680x4320'
        assert result['age_hours']==72 and result['verified']
        assert 2**32 < result['paused_bytes'] == result['actual_offset'] < result['bytes']
        heavy.append((result['bytes'],result['sha256']))
        desktop = read(queue)
        assert desktop['system'].lower().startswith(system)
        assert desktop['ui'] and desktop['pause_ui'] and desktop['download'] and desktop['cleanup']
        db = desktop['database']
        assert db['rows']==rows and db['order'] and db['recovered'] and db['duplicates']==0
    assert heavy[0]==heavy[1]
    assert read('queue')['order_verified'] and read('queue')['rows']==1_000_000
    assert read('stream')['catalog']['unique']==1_000_000
    for name in ['android-8k','QueueProbe','QuickShareProbe','LibraryProbe']:
        assert read(name)['check']=='PASS'
    assert read('android-8k')['resolution']=='7680x4320'
    assert all(read('MotionProbe')[key]['check']=='PASS' for key in ('0','1'))
    for variant in ('debug','release'):
        stats = read(variant+'-tests')
        assert stats['tests']>0 and not any(stats[k] for k in ('skipped','failures','errors','lintErrors'))
    previous=json.loads((ROOT/'verification/motion-1.0.2/release.json').read_text(encoding='utf-8'))
    signers={r['signer'] for r in previous.values()}
    assert len(signers)==1
    checksums = {}
    for line in (FOLDER/'SHA256SUMS').read_text(encoding='utf-8').splitlines():
        sha,name=line.split()
        assert name==Path(name).name and name.startswith('YouKach-1.0.2-r11') and name not in checksums
        assert len(sha)==64
        checksums[name]=sha
        if dist is not None:
            folder='desktop-r11' if '-x64.' in name else '1.0.2-r11'
            with (dist/folder/name).open('rb') as binary:
                assert hashlib.file_digest(binary,'sha256').hexdigest()==sha
    assert len(checksums)==6 and len(read('release'))==2
    for name,apk in read('release').items():
        assert apk['signer'] in signers and not apk['debuggable'] and apk['versionCode']==13
        assert checksums[name]==apk['sha256']
    print('Pause, offsets, media, UI, Android signing and checksums PASS')


if __name__=='__main__':
    verify(Path(sys.argv[1]) if len(sys.argv)>1 else None)
