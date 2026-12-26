"""Verify the assembled binary, including the final manifest after Gradle substitution."""
from pathlib import Path
import hashlib
import re
import subprocess as sp
from zipfile import ZipFile
from timed_audit import ROOT
from launcher import launcher_report

FILE = ROOT / 'app/build/outputs/apk/debug/app-debug.apk'
COMPONENT = 'ru.youkach.app.EngineProbe'
PKG = 'ru.youkach.app.debug'
def inspect(path):
    manifest = sp.check_output(['aapt', 'dump', 'xmltree',str(path),'AndroidManifest.xml'],text=True)
    metadata = sp.check_output(['aapt','dump','badging',str(path)],text=True)
    assert 'android:name' in manifest and f'"{COMPONENT}"' in manifest
    assert re.search(fr'android:targetPackage.*="{re.escape(PKG)}"',manifest)
    assert f'package: name=\'{PKG}\'' in metadata
    assert f'"{PKG}.files"' in manifest
    assert 'application-debuggable' in metadata
    sp.run(['apksigner','verify', str(path)],check=True)
    with ZipFile(path) as apk:
        assert apk.testzip() is None
        engine = (ROOT / 'app/src/main/res/raw/ytdlp').read_bytes()
        assert apk.read('res/raw/ytdlp')==engine
        assert hashlib.sha256(engine).hexdigest()=='64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf'
        for name in ['check.mp4','check.m4a']:
            assert apk.read('assets/'+name)==(ROOT/'app/src/debug/assets'/name).read_bytes()
    launcher_report(path)
    print('Verified launcher, instrumentation, package, provider, signature, embedded runtime and test media')
if __name__ == '__main__': inspect(FILE)
