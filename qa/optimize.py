"""Measure the baseline against immutable snapshots of each optimization for two hours."""
import json
import os
from pathlib import Path
from statistics import median
import subprocess
from timed_audit import monitor, ROOT, OUT

snapshots=ROOT/'.gradle/performance'
sizes=[1_000,10_000,25_000,50_000,10_000,5_000]

def profile(name, size, rounds=9):
    env=dict(os.environ,MEASURE_CLASSES=str(snapshots / name))
    result=subprocess.check_output(['bash','qa/measure.sh',str(size),str(rounds)],cwd=ROOT,text=True,
                                   env=env,timeout=140)
    return json.loads(result)

def measure_pair(index):
    current=snapshots/'current'
    revision=current.read_text().strip() if current.exists() else 'baseline'
    size=sizes[(index//2)%len(sizes)]
    base_first=index%2==0
    before=profile('baseline',size) if base_first else None
    changed=profile(revision,size) if revision!='baseline' else None
    if not base_first:before=profile('baseline',size)
    if changed is not None:
        assert set(before)==set(changed)
        assert all(changed[k]['result']==v['result'] for k,v in before.items())
    return dict(revision=revision,count=size,baseline_first=base_first,before=before,after=changed)

def summarize(name):
    lines=(OUT/'optimization'/'endurance.jsonl').read_text().splitlines()
    rows=[json.loads(line).get('result',{}) for line in lines]
    selected=[r for r in rows if r.get('revision')==name and r.get('after')]
    return summarize_pairs(selected)

def summarize_pairs(selected):
    if not selected:raise RuntimeError('No paired samples available')
    def aggregate(group):
        result={'pairs':len(group),'metrics':{}}
        for key in group[0]['before']:
            metrics={}
            for unit in ('median_ms','median_bytes'):
                before=[r['before'][key][unit] for r in group]
                after=[r['after'][key][unit] for r in group]
                ratios=[a/b for a,b in zip(after,before) if b]
                metrics[unit]=dict(before=median(before),after=median(after),
                    reduction_pct=round(100*(1-median(ratios)),2) if ratios else None)
            result['metrics'][key]=metrics
        return result
    return {str(size):aggregate([r for r in selected if r['count']==size]) for size in sorted({r['count'] for r in selected})}

if __name__=='__main__':
    monitor('optimization',measure_pair,period=60)
