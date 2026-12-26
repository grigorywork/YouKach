"""Run two separate measured passes on build 8. Only completed checks count."""
import argparse
import fcntl
import json
import os
from pathlib import Path
import subprocess as sp
import sys
import time

from compare102 import SIZES, summarize
from cycle102 import record
from endurance import media, formats, run, test_device, unit
from timed_audit import ROOT, DURATION
from verify_update import verify_update
from video_sites import check_handlers
import vk_playlist

LOCAL = ROOT / '.gradle/home8'
DEST = ROOT / 'verification/home-1.0.2'
CASES = ('media','signatures','vk','debug','handlers','release','formats','recent',
         'InputProbe','CatalogProbe','QueueProbe','FolderProbe','EngineProbe',
         'PlayerProbe','HistoryProbe','LibraryProbe')

def profile(revision, size, seed, home):
    classes = LOCAL / revision
    assert (classes/'ru/youkach/app/TransfersKt.class').is_file()
    env = dict(os.environ, MEASURE_CLASSES=str(classes), HOME_PROFILE=str(int(home)))
    cmd = ['bash', 'qa/profile102.sh', str(size), '41', str(seed)]
    return json.loads(sp.check_output(cmd, cwd=ROOT, env=env, timeout=220))

def audit(index, folder, ready):
    # Let the emulator boot independently while the host exercises the release.
    cases = CASES if ready else tuple(c for c in CASES if not c.endswith('Probe'))
    name = cases[index % len(cases)]
    epoch = index // len(cases)
    if name.endswith('Probe'):
        run('adb','shell','input','keyevent','KEYCODE_WAKEUP')
        run('adb','shell','wm','dismiss-keyguard')
        data = test_device(name, timeout=1200)
    elif name == 'media':
        data = media(epoch)
    elif name == 'signatures':
        actual = verify_update(folder)
        assert actual == json.loads((DEST/'release.json').read_text())
        data = {n:r['sha256'] for n,r in actual.items()}
    elif name == 'vk':
        data = vk_playlist.check()
    elif name == 'handlers':
        data = check_handlers()
    elif name == 'formats':
        data = formats()
    elif name == 'recent':
        data = profile('before', SIZES[epoch % len(SIZES)], epoch, True)
    else:
        data = unit(name)
    return dict(name=name, result=data)

def optimization(index):
    size = SIZES[index//2 % len(SIZES)]
    seed = 1000003 * (index//2 + 1)
    first = index%2 == 0
    order = ('before','after') if first else ('after','before')
    results = {}
    for revision in order:
        results[revision] = profile(revision, size, seed, True)
        results[revision].update(profile(revision, size, seed, False))
    before, after = results['before'], results['after']
    assert before.keys() == after.keys()
    for key in before:
        assert before[key]['result'] == after[key]['result'], key
    return dict(name='compare', build='after', base='before', count=size, seed=seed,
                base_first=first, rounds=41, **results)

def timed(stage, folder, device_ready):
    path = DEST/(stage+'.jsonl')
    if stage == 'optimization':
        done = json.loads((DEST/'audit.jsonl').read_text().splitlines()[-1])
        assert done['action']=='end' and done['active_ms'] >= DURATION*1000
    with path.open('a+') as log:
        log.seek(0)
        events = [json.loads(e) for e in log if e.strip()]
        if events and events[-1]['action'] == 'end':
            return
        credit=sum(e['time_ms'] for e in events if e['action']=='pass')
        i=sum(e['action']=='pass' for e in events)
        record(log,action='resume' if events else 'start',stage=stage,active_ms=credit)
        pending = set(CASES) - {e['name'] for e in events if e['action']=='pass'} if stage=='audit' else set()
        while credit < DURATION*1000 or pending:
            ready = device_ready is None or device_ready.is_file()
            if pending and credit >= DURATION*1000 and not ready:
                raise RuntimeError('Android checks still required')
            start=time.monotonic_ns()
            try:
                sample = audit(i,folder,ready) if stage=='audit' else optimization(i)
            except Exception as exc:
                record(log,action='fail',index=i,name=type(exc).__name__,active_ms=credit)
                raise
            duration=(time.monotonic_ns()-start)//1_000_000
            credit+=duration
            record(log,action='pass',index=i,time_ms=duration,active_ms=credit,**sample)
            pending.discard(sample["name"])
            i+=1
        record(log,action='end',active_ms=credit,stage=stage)

if __name__ == '__main__':
    args=argparse.ArgumentParser(description=__doc__)
    args.add_argument('stage', choices=['audit','optimization'])
    args.add_argument('signed',type=Path)
    args.add_argument('--device-ready', type=Path, help='Run host checks until this file exists')
    opt=args.parse_args()
    LOCAL.mkdir(exist_ok=True,parents=True)
    DEST.mkdir(exist_ok=True,parents=True)
    assert (opt.signed/'YouKach-1.0.2-r6.apk').is_file()
    with (LOCAL/'runner.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX|fcntl.LOCK_NB)
        timed(opt.stage,opt.signed,opt.device_ready)
        if opt.stage == 'optimization':
            report = summarize('after', DEST)
            (DEST/'comparison.json').write_text(json.dumps(report,indent=2)+'\n')
