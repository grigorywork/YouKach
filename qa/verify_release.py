"""Read back both signed Android builds. Never opens private signing material."""
from hashlib import sha256
from pathlib import Path
import json
import re
import subprocess as sp
import sys
import zipfile
from timed_audit import ROOT

DEBUG_ONLY = ('TestApp', 'EngineProbe', 'QueueProbe', 'CatalogProbe', 'HistoryProbe')
ARCHES = {'arm64-v8a', 'armeabi-v7a', 'x86_64'}
PREVIOUS_SIGNER = '1f0214acd1e0e00f58da147ae247ae3e63d34f1a303524159483bce2329a75fc'
LIBS = ('python','python.zip','ffmpeg','ffprobe','ffmpeg.zip','qjs')

def inspect(apk, expected):
    def command(*args): return sp.check_output(args, text=True)
    signer_report = command('apksigner','verify','--verbose','--print-certs',str(apk))
    for v in (2,3):
        assert f'Verified using v{v} scheme (APK Signature Scheme v{v}): true' in signer_report
    fingerprint = re.search('certificate SHA-256 digest: ([a-f0-9]+)',signer_report).group(1)
    assert fingerprint == PREVIOUS_SIGNER, 'Signing identity changed'
    command('zipalign','-c','4',str(apk))
    desc=command('aapt','dump','badging',str(apk))
    for prop in ("name='ru.youkach.app'", "versionCode='2'", "versionName='1.0.1'",
                 "sdkVersion:'26'", "targetSdkVersion:'35'", "launchable-activity: name='ru.youkach.app.MainActivity'"):
        assert prop in desc, prop
    assert 'application-debuggable' not in desc
    manifest=command('aapt','dump','xmltree',str(apk),'AndroidManifest.xml')
    assert 'E: instrumentation' not in manifest and 'ru.youkach.app.debug' not in manifest
    with zipfile.ZipFile(apk) as z:
        assert z.testzip() is None
        assert 'assets/check.mp4' not in z.namelist() and 'assets/check.m4a' not in z.namelist()
        for f in z.namelist():
            if re.fullmatch('classes[0-9]*.dex', f):
                code=z.read(f)
                for name in DEBUG_ONLY:
                    assert f'Lru/youkach/app/{name};'.encode() not in code
        resources=command('aapt2','dump','resources',str(apk))
        raw=resources.split(' raw/ytdlp',1)[1].split('(file) ',1)[1].split()[0]
        assert sha256(z.read(raw)).hexdigest()=='64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf'
        abis={f.split('/')[1] for f in z.namelist() if f.startswith('lib/')}
        assert abis == expected, abis
        for arch in abis:
            for lib in LIBS:
                assert 'lib/'+arch+'/lib'+lib+'.so' in z.namelist()
    with apk.open('rb') as binary:
        digest=sha256()
        for block in iter(lambda: binary.read(1<<20),b''):digest.update(block)
    return dict(bytes=apk.stat().st_size,sha256=digest.hexdigest(),signer=fingerprint,
                arch=sorted(abis),engine='2026.12.12',versionCode=2,debuggable=False)

def verify(folder):
    packs={}
    for suffix in ('','-arm64'):
        file=folder/f'YouKach-1.0.1{suffix}.apk'
        packs[file.name]=inspect(file, {'arm64-v8a'} if suffix else ARCHES)
    return packs

if __name__=='__main__':
    folder=Path(sys.argv[1])
    print(json.dumps(verify(folder),indent=2))
