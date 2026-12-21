"""Repeat the optimized debug build's integration tests on a dedicated Android emulator."""
from statistics import median
import argparse
import json
import time
from endurance import test_device
from timed_audit import stamp, OUT

folder = OUT / 'optimization'
log = folder / 'device-series.jsonl'
probes = ['CatalogProbe', 'HistoryProbe', 'QueueProbe', 'EngineProbe']

def series(rounds, interval):
    folder.mkdir(exist_ok=True, parents=True)
    records = [json.loads(row) for row in log.read_text().splitlines()] if log.exists() else []
    for index in range(len(records), rounds):
        start = time.monotonic()
        result = {'start': stamp(), 'round': index + 1}
        for probe in probes:
            result[probe] = test_device(probe)
            print(stamp(), index + 1, probe, result[probe]['check'], flush=True)
        result['end'] = stamp()
        with log.open('a') as f:
            f.write(json.dumps(result, ensure_ascii=False) + '\n')
        records.append(result)
        if index + 1 < rounds:
            time.sleep(max(0, interval - (time.monotonic() - start)))
    return summarize(records)

def summarize(rows):
    assert rows and all(all(row[p]['check'] == 'PASS' for p in probes) for row in rows)
    stats = {'rounds': len(rows)}
    for probe, keys in [('CatalogProbe',['preview_ms','end_ms']), ('EngineProbe',['fetch_ms'])]:
        stats[probe] = {k:median(int(r[probe][k]) for r in rows) for k in keys}
    before, after = [[int(r['HistoryProbe'][f'{variant}_{i}_ms']) for r in rows for i in range(6)]
                     for variant in ('original','compiled')]
    stats['HistoryProbe'] = {'pairs':len(before), 'before_ms':median(before), 'after_ms':median(after),
        'median_reduction_pct':round(100*(1-median(a/b for a,b in zip(after,before))),2)}
    (folder / 'device-summary.json').write_text(json.dumps(stats, indent=2)+'\n')
    return stats

if __name__ == '__main__':
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument('--rounds', type=int, default=10)
    args.add_argument('--interval', type=int, default=420)
    opts = args.parse_args()
    print(series(opts.rounds,opts.interval))
