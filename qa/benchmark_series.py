"""Measure identical workloads on 9 JVMs to reduce dependence on a single warm-up."""
from statistics import median
import subprocess as sp
import sys
import json
from timed_audit import ROOT, OUT, stamp

def measure(n,rounds=11):
    text=sp.check_output(['bash','qa/measure.sh',str(n),str(rounds)],cwd=ROOT,text=True,timeout=150)
    return json.loads(text)

def profile(phase):
    if phase not in ('audit','optimization'):raise ValueError(phase)
    start=stamp()
    rows=[measure(10_000) for _ in range(9)]
    combined={}
    for name in rows[0]:
        assert len({r[name]['result'] for r in rows})==1
        combined[name]={key:median([r[name][key] for r in rows]) for key in rows[0][name]}
    destination=OUT/phase
    destination.mkdir(parents=True,exist_ok=True)
    (destination/'profile.json').write_text(json.dumps(dict(start=start,end=stamp(),count=10_000,
        rounds=11,processes=9,medians=combined,runs=rows),indent=2)+'\n')
    print(phase,combined)
if __name__=='__main__': profile(sys.argv[1])
