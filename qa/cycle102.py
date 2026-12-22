"""Resumable active-time measurement. Only finished, successful checks count."""
import fcntl
import json
import os
from pathlib import Path
import subprocess as sp
import sys
import time
from timed_audit import ROOT, DURATION, stamp

DEST = ROOT / 'verification' / 'audit-1.0.2'
LOCAL = ROOT / '.gradle' / 'cycle102'

def record(log, **event):
    row = dict(utc=stamp(), **event)
    log.write(json.dumps(row, ensure_ascii=False, separators=(',', ':')) + '\n')
    log.flush()
    os.fsync(log.fileno())
    print(row['utc'], event['action'], event.get('index',''), event.get('name',''), event['active_ms'],flush=True)

def session(stage, folder):
    path = DEST / (stage + '.jsonl')
    with path.open('a+') as log:
        log.seek(0)
        events = [json.loads(line) for line in log if line.strip()]
        if events and events[-1]['action'] == 'end':
            return
        credit = sum(e['time_ms'] for e in events if e['action']=='pass')
        i = sum(e['action'] in ('pass','fail') for e in events)
        record(log, action='resume' if events else 'start', active_ms=credit, stage=stage)
        while credit < DURATION*1000:
            with (LOCAL/'resource.lock').open('a') as lock:
                fcntl.flock(lock, fcntl.LOCK_EX)
                cmd=[sys.executable,'qa/workload102.py',stage,str(i),str(folder)]
                start=time.monotonic_ns()
                try:
                    job=sp.run(cmd, cwd=ROOT, timeout=600, capture_output=True, text=True)
                    duration=(time.monotonic_ns()-start)//1_000_000
                    if job.returncode:
                        raise ValueError('child failed')
                    sample=json.loads(job.stdout)
                    assert 'name' in sample
                except (ValueError, AssertionError, sp.TimeoutExpired) as exc:
                    if isinstance(exc, sp.TimeoutExpired):
                        diagnostic='Timed out'
                    else:
                        diagnostic=job.stderr[-9000:]+'\n'+job.stdout[-3000:]
                    (LOCAL/f'{stage}-{i}.log').write_text(diagnostic)
                    record(log, action='fail',index=i,active_ms=credit,name=type(exc).__name__)
                else:
                    credit+=duration
                    record(log, action='pass',index=i,time_ms=duration,active_ms=credit,**sample)
                i+=1
        record(log,action='end',active_ms=credit,stage=stage)

if __name__=='__main__':
    folder=Path(sys.argv[1]).resolve()
    assert (folder/'YouKach-1.0.2.apk').is_file()
    LOCAL.mkdir(parents=True,exist_ok=True)
    DEST.mkdir(parents=True,exist_ok=True)
    with (LOCAL/'runner.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX|fcntl.LOCK_NB)
        for stage in ('audit','optimization'):
            session(stage,folder)
