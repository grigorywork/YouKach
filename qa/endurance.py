"""Local two-hour regression session on an isolated Android emulator and Linux.

Run from the root with a debug APK already installed, adb on PATH, GRADLE_COMMAND
set optionally to the Gradle executable, plus one argument locating signed APKs.
"""
import json
import os
from pathlib import Path
import re
import subprocess as sp
import sys
import time
from timed_audit import monitor, ROOT, OUT
from verify_release import verify
from engine_check import exercise, CASES
from quality import select
from catalog import run as catalog
from record_checks import collect

def run(*cmd,timeout=240):
    p=sp.run(cmd,cwd=ROOT,stdout=sp.PIPE,stderr=sp.STDOUT,text=True,timeout=timeout)
    if p.returncode:
        # Keep raw command diagnostics local.
        (ROOT/'.gradle'/'audit-failure.log').write_text(p.stdout[-8000:])
        raise RuntimeError(f'{Path(str(cmd[0])).name} exited with {p.returncode}')
    return p.stdout

def test_device(probe, timeout=390):
    config=run('adb','shell','getprop','ro.kernel.qemu').strip()
    if config!='1': raise RuntimeError("Only a dedicated test emulator may run the endurance tests")
    component=f'ru.youkach.app.debug/ru.youkach.app.{probe}'
    output=run('adb','shell','am','instrument','-w',component,timeout=timeout)
    fields=dict(re.findall(r'INSTRUMENTATION_RESULT: (\w+)=(.*)',output))
    if fields.get('check')!='PASS' or 'INSTRUMENTATION_CODE: -1' not in output:
        (ROOT/'.gradle'/'probe-failure.log').write_text(output)
        raise RuntimeError(f"{probe} failed in {fields.get('phase','instrumentation')}")
    return fields

def unit(variant):
    run(os.getenv('GRADLE_COMMAND','./gradlew'),'--offline',
        ':app:test'+variant.capitalize()+'UnitTest','--rerun','-PemulatorOnly',timeout=450)
    result=collect(variant)
    return dict(variant=variant,tests=result['tests'])

def media(index):
    rows=[exercise(CASES[(index+n)%len(CASES)]) for n in range(len(CASES))]
    return rows

def formats():
    cases=[select(p,a) for p in (False,True) for a in (False,True)]
    assert all(c['correct'] for c in cases)
    return dict(formatChecks=len(cases),**catalog())

def check(index):
    slot=index%8
    if slot in (0,4):return {'queue':test_device('QueueProbe')}
    if slot==1:return {'jvm':unit('debug')}
    if slot==2:return {'media':media(index//8)}
    if slot==3:
        actual=verify(Path(sys.argv[1]))
        assert actual==json.loads((OUT/'stage6/release.json').read_text())
        return {'signatures':len(actual)}
    if slot==5:return {'engine':test_device('EngineProbe')}
    if slot==6:return {'jvm':unit('release')}
    return {'streams':formats()}

if __name__=='__main__':
    if len(sys.argv)!=2: raise SystemExit('Specify folder with signed APKs')
    monitor('audit',check,period=60)
