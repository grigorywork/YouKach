"""Timed successful tests, two hours by default. Local fixtures only, no accounts or signing keys."""
import argparse
from collections import Counter
import json
import platform
import re
import sys
import shutil
import tempfile
import time
from datetime import datetime, timezone
from post_ports import PY, ROOT, android, desktop, run

HOUR_MS = 3600000
PACKAGE = 'ru.youkach.app.debug'
START = ['audio','resume-audio','ui-10000','resume','resume8k','ui-1000000','8k-large']
DESKTOP = ['audio','ui-25000','ui-50000','resume','ui-100000','8k-small','resume-audio','ui-10000']
PHONE = ['audio','AudioQueueProbe','QuickShareProbe','QueueProbe','android8k','resume','catalog1m','queue1m',
         'channel-m4a','playlist-m4a','channel-mp3','playlist-mp3','files10k','MotionProbe']


def probe(name, scenario="foreground", mode="standard"):
    result = run(['adb','shell','am','instrument','-w','-e','managed','yes',
                  '-e','scenario',scenario,'-e','mode',mode,PACKAGE+'/ru.youkach.app.'+name],timeout=600)
    values = dict(re.findall(r'INSTRUMENTATION_RESULT: (\w+)=(.*)',result))
    if values.get('check')!='PASS' or 'INSTRUMENTATION_CODE: -1' not in result:
        raise RuntimeError(result[-4000:])
    return values


def execute(system,name):
    if system=='android':
        if name=='audio':
            data=probe('EngineProbe',mode='audio')
            assert data['mp3Copy']==data['retrySource']=='PASS'
            assert 'audio/mpeg' in data['videoMp3'] and 'audio/mp4a-latm' in data['mux']
            return data
        if name.startswith(('channel-','playlist-')):
            source,fmt=name.split('-')
            data=json.loads(run(['bash','qa/hard_playlists.sh','1000000','512'], HEAP='768m',
                                MODE='stream' if source=='channel' else 'queue', AUDIO_FORMAT=fmt))
            result=data.get('catalog',data)
            assert result['format']==fmt and result['source']==source and result['order_verified']
            assert result['formats_per_url']==3 and result['unique']>=800000
            return data
        if name.endswith('Probe'):
            data=probe(name)
            if name=='AudioQueueProbe':
                assert int(data['saved'])==28 and int(data['paused'])==14 and data['resume']=='PASS'
            if name=='QueueProbe':
                assert data['pauseNotices']==data['quickResume']=='PASS'
            if name=='PlayerProbe':
                assert data['documentBoundary']=='PASS'
                for ext in ('','mp3','m4a'):
                    assert data['mediaStore'+ext]==data['mediaStore'+ext+'Delete']=='PASS'
                    assert int(data['mediaStore'+ext+'Frames'])>0
                assert data['removed']=='PASS'
            if name=='LibraryProbe':
                assert data['picker']==data['slim']==data['filters']==data['equalActions']=='PASS'
            if name=='MotionProbe':
                assert int(data['rows'])>=2048 and data['anchor']==data['restored']
                assert int(data['reversals'])==12 and data['draft']=='PASS'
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
    if name=='audio':
        run([PY,'desktop/test.py','--audio','--rows','500'] + (['--headless'] if system=='linux' else []))
        data=json.loads((ROOT/'desktop/build'/('checks-'+system)/'checks.json').read_text(encoding='utf-8'))
        assert data['parallel_preference'] and data['audio_ui'] and data['audio_playlist'] and data['copy_audio'] and data['filters_ui']
        assert data['offline_audio_retry']==4 and data['offline_lookups']==0 and data['audio_tamper_rejected']
        return data
    if name=='resume-audio':
        data=json.loads(run([PY,'desktop/resume.py','--audio']))
        assert data['system']==system and len(data['cases'])==2
        assert all(c['verified'] and c['changed_source_rejected'] for c in data['cases'])
        return data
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
        assert data['pause_ui'] and data['preview'] and data['database']['order'] and data['private_storage']
        assert data['database']['cancel_cleanup'] and data['trust'] and data['list_ui']
    return data


def measurements(result):
    # Report in-app work separately from JVM/SDK launch and fixture creation.
    if not isinstance(result,dict):
        return {}
    section=result.get('catalog') or result.get('database') or result
    if not isinstance(section,dict):
        return {}
    keys=('elapsed_ms','overview_us','slowest_queue_page_ms','first_batch_ms','sampled_heap_bytes','fetch_ms')
    return {key:int(section[key]) for key in keys if str(section.get(key)).isdigit()}


def main():
    if not __debug__:
        raise RuntimeError('Assertions required')
    parser=argparse.ArgumentParser()
    parser.add_argument('system', choices=['windows','linux','android'])
    parser.add_argument('--hours', type=int, default=2, choices=[2,3,4])
    parser.add_argument('--shared-five',action='store_true',help='One third of five hours per platform')
    parser.add_argument('--motion-audit',action='store_true',help='Ten additional minutes of Android navigation stress')
    args=parser.parse_args()
    target=600000 if args.motion_audit else args.hours * HOUR_MS
    if args.shared_five:
        if args.motion_audit:
            parser.error('Choose the shared run or the motion check')
        target=5*HOUR_MS//3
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
        if system!='android':
            record['temp_free_mib']=shutil.disk_usage(tempfile.gettempdir()).free//(1024*1024)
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
            emit('pass',case=case,duration_ms=duration,measurements=measurements(result),
                 result=result if passed[case]==1 else None)
            index+=1
            break
    assert all(passed[c] for c in initial+cycle)
    emit('end',passed=passed,failed=failed)


if __name__=='__main__':
    main()
