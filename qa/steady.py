"""Complement the short cold-JVM series with longer runs to reduce JIT timing noise."""
import json
from optimize import profile, snapshots, summarize_pairs
from timed_audit import stamp, OUT

destination = OUT / 'optimization'
rounds = 45

def sample(revision, size, base_first):
    before = profile('baseline', size, rounds) if base_first else None
    after = profile(revision, size, rounds)
    if not base_first:
        before = profile('baseline', size, rounds)
    assert before.keys() == after.keys()
    assert all(v['result'] == after[k]['result'] for k, v in before.items())
    return dict(utc=stamp(), revision=revision, count=size, baseline_first=base_first,
                rounds=rounds, before=before, after=after)

if __name__ == '__main__':
    revision = (snapshots / 'current').read_text().strip()
    assert revision != 'baseline'
    sizes = [1_000, 5_000, 10_000, 25_000, 50_000]
    rows = []
    output = destination / 'steady.jsonl'
    with output.open('w') as stream:
        for i in range(8):
            for size in sizes if i % 2 == 0 else reversed(sizes):
                row = sample(revision, size, i % 2 == 0)
                rows.append(row)
                stream.write(json.dumps(row) + '\n')
                stream.flush()
                print(row['utc'], 'pair', len(rows), 'rows', size, flush=True)
    (destination / 'steady-summary.json').write_text(json.dumps(summarize_pairs(rows), indent=2)+'\n')
