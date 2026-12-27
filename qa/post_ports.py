"""One independent four-hour log per OS. Only successful child processes contribute time."""
import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import platform
import subprocess as sp
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
TARGET = 4*60*60*1000
PY = sys.executable
ANDROID = ['android8k','catalog1m','history50k','files10k','queue1m','MotionProbe',
           'LauncherProbe','InputProbe','QuickShareProbe','CatalogProbe','QueueProbe',
           'EngineProbe','FolderProbe','HistoryProbe','PlayerProbe','LibraryProbe',
           'codecs','native_collections','social_collections','vk_playlist','mail_transport','container_checks']


def run(cmd, timeout=3600, **extra):
    result = sp.run(cmd, cwd=ROOT, timeout=timeout, text=True, capture_output=True,
                    env=dict(os.environ,PYTHONUTF8='1',PYTHONOPTIMIZE='0',**extra))
    if result.returncode:
        # Keep terminal output limited to test diagnostics. This suite never uses real accounts.
        print((result.stderr or result.stdout)[-2400:], file=sys.stderr,flush=True)
        raise RuntimeError(f'{Path(str(cmd[0])).name} returned {result.returncode}')
    return result.stdout


def android(name):
    if name.endswith('Probe'):
        return json.loads(run([PY,'qa/motion_audit.py','sample',name,'12','.', '0'],timeout=2000))
    if name == 'history50k':
        data = json.loads(run(['bash','qa/hard_android.sh','50000'],timeout=4000))
        assert data['check']=='PASS' and data['remaining']==37500
        return data
    if name in ('queue1m','catalog1m'):
        mode = 'queue' if name=='queue1m' else 'stream'
        data = json.loads(run(['bash','qa/hard_playlists.sh','1000000','512'], HEAP='768m',MODE=mode))
        assert data.get('catalog',data)['order_verified']
        return data
    if name=='codecs':
        data = json.loads(run([PY,'qa/hard_codecs.py']))
        return {key:v['decoded_frames'] for key,v in data['cases'].items()}
    if name=='files10k':
        data = json.loads(run([PY,'qa/hard_batch.py','--count','10000']))
        assert data['hashes_verified']==10000 and data['partial_files']==0
        return data
    if name=='android8k':
        return json.loads(run([PY,'qa/android_8k.py']))
    data = json.loads(run([PY,f'qa/{name}.py']))
    assert data
    return dict(checked=list(data))


def desktop(name, system):
    if name.startswith('8k'):
        data = json.loads(run([PY,'desktop/large.py'] + (['--large'] if name=='8k-large' else []),timeout=3900))
        assert data['hash_verified'] and data['frames']>0 and data['progress']['monotonic']
        return data
    n=int(name.split('-')[-1])
    run([PY,'desktop/test.py','--rows',str(n)] + (['--headless'] if system=='linux' else []))
    data = json.loads((ROOT/'desktop/build'/('checks-'+system)/'checks.json').read_text(encoding='utf-8'))
    assert data['database']['rows']==n and data['ui'] and data['download'] and data['cleanup']
    return data


def pick(system,index):
    if system=='android':
        return ANDROID[index % len(ANDROID)]
    # Bound cumulative disk writes. Vary queue scale and keep exercising the complete GUI and engine.
    initial = ['ui-10000','8k-large','ui-1000000','ui-100000','8k-small']
    if index < len(initial):
        return initial[index]
    cycle = ['ui-10000','ui-25000','ui-50000','ui-15000','8k-small','ui-100000']
    return cycle[(index-len(initial))%len(cycle)]


def audit(system,log):
    actual=platform.system().lower()
    if system != 'android' and actual != system:
        raise RuntimeError(f'Requested {system}, actual {actual}')
    if system=='android':
        assert run(['adb','shell','getprop','ro.kernel.qemu']).strip()=='1'
        assert 'versionCode=12 ' in run(['adb','shell','dumpsys','package','ru.youkach.app.debug'])
    events = [json.loads(line) for line in log if line.strip()]
    active, index = 0,0
    for event in events:
        assert event['system']==system and event['index']==index
        if event['action']=='pass':
            assert event['case']==pick(system,index) and event['time_ms']>0
            active += event['time_ms']
            index+=1
        assert event['active_ms']==active
    if events and events[-1]['action']=='end':
        assert active>=TARGET
        return

    def write(action,**fields):
        event=dict(system=system,utc=datetime.now(timezone.utc).isoformat(timespec='seconds'),
            action=action,index=index,active_ms=active,**fields)
        raw=json.dumps(event,separators=(',',':'),ensure_ascii=True)
        log.write(raw+'\n')
        log.flush()
        os.fsync(log.fileno())
        print('YouKachAudit '+raw,flush=True)
    write('resume' if events else 'start',target_ms=TARGET)
    minimum=len(ANDROID) if system=='android' else 5
    while active<TARGET or index<minimum:
        name=pick(system,index)
        for attempt in range(2):
            start=time.monotonic_ns()
            try:
                result = android(name) if system=='android' else desktop(name,system)
            except Exception as exc:
                write('fail',case=name,error=type(exc).__name__)
                if attempt:
                    raise
                continue
            elapsed=(time.monotonic_ns()-start)//1_000_000
            active+=elapsed
            write('pass',case=name,time_ms=elapsed,result=result)
            index+=1
            break
    write('end',target_ms=TARGET)


if __name__=='__main__':
    if not __debug__:
        raise RuntimeError('Assertions must be enabled')
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('system',choices=['android','linux','windows'])
    args=parser.parse_args()
    folder=ROOT/'desktop/build'
    folder.mkdir(parents=True,exist_ok=True)
    with (folder/('audit-'+args.system+'.lock')).open('a+b') as handle:
        if os.name=='nt':
            import msvcrt
            handle.seek(0)
            msvcrt.locking(handle.fileno(),msvcrt.LK_NBLCK,1)
        else:
            import fcntl
            fcntl.flock(handle,fcntl.LOCK_EX|fcntl.LOCK_NB)
        with (folder/('audit-'+args.system+'.jsonl')).open('a+',encoding='utf-8') as stream:
            stream.seek(0)
            audit(args.system,stream)
