"""Resumable, timed local endurance checks. Record successful and failed samples separately."""
from datetime import datetime, timezone
from pathlib import Path
import fcntl
import json
import sys
import time
import traceback

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'verification' / 'audit-1.0.1'
DURATION = 2 * 60 * 60

def stamp():
    return datetime.now(timezone.utc).isoformat(timespec='seconds')

def emit(log, **event):
    record = dict(utc=stamp(), **event)
    log.write(json.dumps(record, ensure_ascii=False) + '\n')
    log.flush()
    if event['action'] != 'check' or event.get('error') or event['index'] % 10 == 0:
        print(record, flush=True)

def monitor(stage, check, period=60):
    assert stage in ('audit','optimization')
    directory = OUT / stage
    directory.mkdir(exist_ok=True, parents=True)
    with (directory / 'endurance.jsonl').open('a+', encoding='utf-8') as log:
        fcntl.flock(log, fcntl.LOCK_EX | fcntl.LOCK_NB)
        log.seek(0)
        lines = [json.loads(line) for line in log if line.strip()]
        previous = [l for l in lines if l['action']=='check']
        if lines and lines[-1]['action']=='end':
            print('Already finished', lines[-1])
            return
        credit = previous[-1]['elapsed_s'] if previous else 0
        index = len(previous)
        failed = sum('error' in l for l in previous)
        emit(log,action='resume' if lines else 'start',stage=stage,elapsed_s=credit)
        anchor = time.monotonic()
        while True:
            start = time.monotonic()
            try:
                sample = dict(result=check(index))
            except Exception as exc:
                sample = dict(error=type(exc).__name__,reason=str(exc)[:300])
                traceback.print_exc(file=sys.stderr)
                failed += 1
            now = time.monotonic()
            elapsed = credit + now - anchor
            emit(log,action='check',index=index,elapsed_s=round(elapsed,3),
                 runtime_s=round(now-start,3),**sample)
            if elapsed >= DURATION: break
            index += 1
            time.sleep(max(0,min(DURATION-elapsed,period-(now-start))))
        emit(log,action='end',stage=stage,checks=index+1,failures=failed,elapsed_s=round(elapsed,3))
