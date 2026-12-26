"""Paired, reproducible JVM comparisons, alternating run order and checking output."""
from cycle102 import LOCAL, ROOT, DEST
import json
import os
import subprocess as sp
from statistics import median

SIZES = (1000, 10000, 5000, 25000, 50000)

def profile(build,count,iterations,seed):
    env=dict(os.environ,MEASURE_CLASSES=str(LOCAL/build))
    args=['bash','qa/profile102.sh',str(count),str(iterations),str(seed)]
    return json.loads(sp.check_output(args,cwd=ROOT,text=True,env=env,timeout=200))

def pair(index,build):
    base=(LOCAL/'reference').read_text().strip()
    size=SIZES[index//2%len(SIZES)]
    seed=1000003*(index//2+1)
    first=index%2==0
    rounds=31
    order=(base,build) if first else (build,base)
    results=[profile(b,size,rounds,seed) for b in order]
    before,after=results if first else results[::-1]
    assert before.keys()==after.keys()
    for key in before:
        assert before[key]['result']==after[key]['result'], key
    return dict(name='compare',build=build,base=base,count=size,seed=seed,base_first=first,
                rounds=rounds,before=before,after=after)

def summarize(name, destination=DEST):
    lines=(destination/'optimization.jsonl').read_text().splitlines()
    data=[json.loads(line) for line in lines]
    sample=[r for r in data if r.get('name')=='compare' and r['build']==name]
    assert sample
    assert len({r['base'] for r in sample})==1
    def aggregate(group):
        measurements={}
        for key in group[0]['before']:
            measures={}
            for unit in ('median_ms','median_bytes'):
                before=[r['before'][key][unit] for r in group]
                after=[r['after'][key][unit] for r in group]
                ratios=[a/b for a,b in zip(after,before) if b]
                measures[unit]=dict(before=round(median(before),5),after=round(median(after),5),
                                    reduction_pct=round(100*(1-median(ratios)),2) if ratios else None)
            measurements[key]=measures
        return dict(pairs=len(group),base_first=sum(r['base_first'] for r in group),results=measurements)
    return dict(base=sample[0]['base'],revision=name,all_sizes=aggregate(sample),
        by_size={str(n):aggregate([r for r in sample if r['count']==n]) for n in SIZES if any(r['count']==n for r in sample)})

if __name__=='__main__':
    import sys
    print(json.dumps(summarize(sys.argv[1]),indent=2))
