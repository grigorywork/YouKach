"""Recompute the elapsed time and required checks independently for each platform."""
import argparse
from collections import Counter
import json
from pathlib import Path
from post_ports import ANDROID, ROOT, TARGET, pick

SYSTEMS = ('windows', 'linux', 'android')


def validate(file,system):
    events = [json.loads(row) for row in file.read_text(encoding='utf-8').splitlines() if row.strip()]
    assert events[0]['action']=='start' and events[-1]['action']=='end'
    assert events[0]['target_ms']==events[-1]['target_ms']==TARGET
    assert sum(e['action']=='end' for e in events)==1
    elapsed,index=0,0
    checks=Counter()
    failures=[]
    unresolved=set()
    for event in events:
        assert event['system']==system and event['index']==index
        action=event['action']
        assert action in ('start','resume','pass','fail','end')
        if action in ('pass','fail'):
            name=event['case']
            assert name == pick(system,index)
            if action=='fail':
                failures.append([name,event['utc']])
                unresolved.add(name)
            else:
                value=event['result']
                assert event['time_ms']>0
                elapsed+=event['time_ms']
                index+=1
                checks[name]+=1
                unresolved.discard(name)
                if system in ('windows','linux'):
                    if name.startswith('ui-'):
                        assert value['system'].lower().startswith(system)
                        assert value['ui'] and value['download'] and value['preview'] and value['cleanup']
                        db=value['database']
                        assert db['rows']==int(name.split('-')[-1])
                        assert db['duplicates']==0 and db['order'] and db['recovered']
                    else:
                        assert value['system']==system and value['frames']>0
                        assert value['video']==dict(width=7680,height=4320)
                        assert value['hash_verified'] and value['progress']['monotonic']
                        assert value['progress']['max_bytes']==value['bytes']
                        if name=='8k-large':
                            assert 2**32<value['resume_offset']<=value['interrupted_at']<value['bytes']
                elif name=='android8k':
                    assert value['resolution']=='7680x4320' and value['check']=='PASS'
                elif name=='files10k':
                    assert value['requests']==value['hashes_verified']==10000
                    assert value['repeated_requests']==value['partial_files']==0
                elif name=='history50k':
                    assert value['rows']==50000 and value['remaining']==37500
                elif name=='queue1m':
                    assert value['rows']==1000000 and value['order_verified'] and value['repeat_insertions']==0
                elif name=='catalog1m':
                    assert value['catalog']['unique']==1000000 and value['catalog']['order_verified']
                elif name=='MotionProbe':
                    assert all(value[key]['check']=='PASS' for key in ('0','1'))
                elif name.endswith('Probe'):
                    assert value['check']=='PASS'
        assert event['active_ms']==elapsed
    mandatory = ANDROID if system=='android' else [pick(system,i) for i in range(5)]
    assert not unresolved and elapsed>=TARGET and all(checks[item]>0 for item in mandatory)
    return dict(start=events[0]['utc'],end=events[-1]['utc'],active_ms=elapsed,passed=index,
                failed_attempts=failures,checks=checks)


if __name__=='__main__':
    if not __debug__:
        raise RuntimeError('Assertions must be enabled')
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder',type=Path,nargs='?',default=ROOT/'verification/desktop-1.0.2')
    args=parser.parse_args()
    summary={name:validate(args.folder / ('audit-'+name+'.jsonl'),name) for name in SYSTEMS}
    print(json.dumps(summary,indent=2))
