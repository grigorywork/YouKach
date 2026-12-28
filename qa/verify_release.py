"""Read back both signed Android builds. Never opens private signing material."""
from hashlib import sha256
from pathlib import Path
import json
import re
import subprocess as sp
import sys
import zipfile
from timed_audit import ROOT

DEBUG_ONLY = ('TestApp', 'AudioQueueProbe', 'EngineProbe', 'QueueProbe', 'CatalogProbe', 'HistoryProbe', 'InputProbe', 'FolderProbe', 'PlayerProbe', 'LibraryProbe', 'QuickShareProbe', 'LauncherProbe', 'MotionProbe', 'ResumeProbe')
ARCHES = {'arm64-v8a', 'armeabi-v7a', 'x86_64'}
PREVIOUS_SIGNER = '1f0214acd1e0e00f58da147ae247ae3e63d34f1a303524159483bce2329a75fc'
LIBS = ('python','python.zip','ffmpeg','ffprobe','ffmpeg.zip','qjs')

def inspect(apk, expected, version, code):
    def command(*args): return sp.check_output(args, text=True)
    signer_report = command('apksigner','verify','--verbose','--print-certs',str(apk))
    for v in (2,3):
        assert f'Verified using v{v} scheme (APK Signature Scheme v{v}): true' in signer_report
    fingerprint = re.search('certificate SHA-256 digest: ([a-f0-9]+)',signer_report).group(1)
    assert fingerprint == PREVIOUS_SIGNER, 'Signing identity changed'
    return dict(inspect_payload(apk, expected, version, code), signer=fingerprint)


def inspect_payload(apk, expected, version, code):
    """Check packaging in unprivileged CI. Only inspect() authenticates a signed release."""
    def command(*args): return sp.check_output(args, text=True)
    command('zipalign','-c','4',str(apk))
    desc=command('aapt','dump','badging',str(apk))
    for prop in ("name='ru.youkach.app'", f"versionCode='{code}'", f"versionName='{version}'",
                 "sdkVersion:'26'", "targetSdkVersion:'35'", "launchable-activity: name='ru.youkach.app.MainActivity'"):
        assert prop in desc, prop
    assert 'application-debuggable' not in desc
    manifest=command('aapt','dump','xmltree',str(apk),'AndroidManifest.xml')
    assert 'E: instrumentation' not in manifest and 'ru.youkach.app.debug' not in manifest
    with zipfile.ZipFile(apk) as z:
        assert z.testzip() is None
        assert all('assets/check.'+ext not in z.namelist() for ext in ('mp4','m4a','mp3'))
        for f in z.namelist():
            if re.fullmatch('classes[0-9]*.dex', f):
                dex=z.read(f)
                for name in DEBUG_ONLY:
                    assert f'Lru/youkach/app/{name};'.encode() not in dex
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
    return dict(bytes=apk.stat().st_size,sha256=digest.hexdigest(),
                arch=sorted(abis),engine='2026.12.12',versionCode=code,debuggable=False)

def verify(folder):
    versions = {'1.0': 18, '1.0.2': 3, '1.0.1': 2}
    version, = [v for v in versions if (folder / f'YouKach-{v}.apk').is_file()]
    code = versions[version]
    packs={}
    for suffix in ('','-arm64'):
        file=folder/f'YouKach-{version}{suffix}.apk'
        packs[file.name]=inspect(file, {'arm64-v8a'} if suffix else ARCHES, version, code)
    return packs

if __name__=='__main__':
    folder=Path(sys.argv[1])
    print(json.dumps(verify(folder),indent=2))
