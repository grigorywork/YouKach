"""Timed successful tests, two hours by default. Local fixtures only, no accounts or signing keys."""
import argparse
from collections import Counter
import json
import platform
import re
import sys
import time
from datetime import datetime, timezone
from post_ports import PY, ROOT, android, desktop, run

HOUR_MS = 3600000
PACKAGE = 'ru.youkach.app.debug'
START = ['ui-10000','resume','resume8k','ui-1000000','8k-large']
DESKTOP = ['ui-25000','ui-50000','resume','ui-100000','8k-small','ui-10000']
PHONE = ['QuickShareProbe','QueueProbe','android8k','resume','catalog1m','queue1m','files10k','MotionProbe']


def probe(name, scenario="foreground"):
    result = run(['adb','shell','am','instrument','-w','-e','managed','yes',
                  '-e','scenario',scenario,PACKAGE+'/ru.youkach.app.'+name],timeout=600)
    values = dict(re.findall(r'INSTRUMENTATION_RESULT: (\w+)=(.*)',result))
    if values.get('check')!='PASS' or 'INSTRUMENTATION_CODE: -1' not in result:
        raise RuntimeError(result[-1000:])
    return values


def execute(system,name):
    if system=='android':
        if name.endswith('Probe'):
            data=probe(name)
            if name=='QueueProbe':
                assert data['pauseNotices']==data['quickResume']=='PASS'
            if name=='LibraryProbe':
                assert data['slim']=='PASS' and data['equalActions']=='PASS'
            if name=='QuickShareProbe':
                assert data['startAlerts']=='1' and data['privateOneShot']=='PASS'
                assert data['progressImportance']=='2'
                assert data['choosers']=='1' and data['downloads']=='1' and data['readOnlyFile']=='PASS'
            return data
        if name=='resume':
            data=json.loads(run([PY,'qa/android_resume.py']))
            assert [v['age_hours'] for v in data['cases']]==[48,72]
            assert all(v['verified'] and v['actual_offset']==v['paused_bytes']>0 for v in data['cases'])
            return data
        return android(name)
    if name in ('resume','resume8k'):
        script='desktop/resume_large.py' if name=='resume8k' else 'desktop/resume.py'
        data=json.loads(run([PY,script]))
        assert data['system']==system
        if name=='resume8k':
            assert data['verified'] and data['actual_offset']==data['paused_bytes']>2**32
        else:
            assert len(data['cases'])==3 and all(c['verified'] for c in data['cases'])
        return data
    data=desktop(name,system)
    if name.startswith('ui-'):
        assert data['pause_ui'] and data['preview'] and data['database']['order']
        assert data['database']['cancel_cleanup'] and data['trust'] and data['list_ui']
    return data


def main():
    if not __debug__:
        raise RuntimeError('Assertions required')
    parser=argparse.ArgumentParser()
    parser.add_argument('system', choices=['windows','linux','android'])
    parser.add_argument('--hours', type=int, default=2, choices=[2,4])
    parser.add_argument('--motion-audit',action='store_true',help='Ten additional minutes of Android navigation stress')
    args=parser.parse_args()
    target=600000 if args.motion_audit else args.hours * HOUR_MS
    if args.motion_audit and args.system!='android':
        parser.error('Motion audit requires Android')
    system=args.system
    if system=='android':
        assert run(['adb','shell','getprop','ro.kernel.qemu']).strip()=='1'
        assert PACKAGE in run(['adb','shell','dumpsys','package',PACKAGE])
        cycle=['MotionProbe'] if args.motion_audit else PHONE
        initial=[]
    else:
        assert platform.system().lower()==system
        cycle=DESKTOP
        initial=START
    passed=Counter()
    failed=Counter()
    elapsed=0
    index=0
    def emit(event,**fields):
        record=dict(system=system,utc=datetime.now(timezone.utc).isoformat(timespec='seconds'),
                    event=event,index=index,active_ms=elapsed,**fields)
        print('YKRun '+json.dumps(record,separators=(',',':'),ensure_ascii=True),flush=True)
    emit('start',target_ms=target)
    while elapsed<target:
        case=initial[index] if index<len(initial) else cycle[(index-len(initial))%len(cycle)]
        for attempt in range(2):
            start=time.monotonic_ns()
            try:
                result=execute(system,case)
            except Exception as error:
                failed[case]+=1
                emit('fail',case=case,kind=type(error).__name__)
                if attempt:
                    raise
                print(str(error)[-900:],file=sys.stderr,flush=True)
                continue
            duration=(time.monotonic_ns()-start)//1000000
            elapsed+=duration
            passed[case]+=1
            emit('pass',case=case,duration_ms=duration,result=result if passed[case]==1 else None)
            index+=1
            break
    assert all(passed[c] for c in initial+cycle)
    emit('end',passed=passed,failed=failed)


if __name__=='__main__':
    main()
