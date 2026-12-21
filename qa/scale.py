"""Measure throughput and allocation trends at several channel sizes, in a clean JVM."""
from benchmark_series import measure
from timed_audit import OUT, stamp
import json
import sys

def execute(phase):
    assert phase in ('audit','optimization')
    sizes=[100,500,1000,5000,10000,25000,50000]
    rows={n:measure(n,7) for n in sizes}
    for size, data in rows.items():
        for key in ('parse_rows','parse_links','display_order'):
            if data[key]['result']!=size:raise AssertionError(key)
    (OUT/phase/'scale.json').write_text(json.dumps({'utc':stamp(),'workloads':rows},indent=2)+'\n')
    print('All sizes verified:',sizes)
if __name__=='__main__': execute(sys.argv[1])
