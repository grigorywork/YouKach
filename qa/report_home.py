"""Recompute the build 8 checks from saved results, without an emulator."""
from collections import Counter
import json
from compare102 import summarize
from home_cycle import CASES, DEST, DURATION, SIZES


def read(name):
    return json.loads((DEST / name).read_text())


def check_log(stage):
    rows = [json.loads(line) for line in (DEST / (stage + '.jsonl')).read_text().splitlines()]
    assert rows[0]['action'] == 'start' and rows[-1]['action'] == 'end'
    total = 0
    passed = []
    for row in rows:
        if row['action'] == 'pass':
            assert row['index'] == len(passed)
            assert row['time_ms'] >= 0
            total += row['time_ms']
            passed.append(row)
        assert row['active_ms'] == total
    assert total >= DURATION * 1000
    return passed, dict(start=rows[0]['utc'], end=rows[-1]['utc'], active_ms=total,
                        passed=len(passed), failed=sum(r['action'] == 'fail' for r in rows))


def verify():
    audit, first = check_log('audit')
    runs, second = check_log('optimization')
    assert first['end'] <= second['start']
    first['cases'] = Counter(r['name'] for r in audit)
    assert set(first['cases']) == set(CASES)
    baseline = read('baseline/release.json')
    hashes = {k: v['sha256'] for k, v in baseline.items()}
    for row in audit:
        if row['name'] == 'signatures':
            assert row['result'] == hashes
        if row['name'].endswith('Probe'):
            assert row['result']['check'] == 'PASS'
    for i, row in enumerate(runs):
        assert row['count'] == SIZES[i // 2 % len(SIZES)]
        assert row['base_first'] == (i % 2 == 0)
        assert row['before'].keys() == row['after'].keys()
        for key, value in row['before'].items():
            assert value['result'] == row['after'][key]['result']
    assert read('comparison.json') == summarize('after', DEST)
    tests = {}
    for variant in ('debug', 'release'):
        result = read(variant + '-tests.json')
        assert result['tests'] > 0
        assert not any(result[k] for k in ('skipped', 'failures', 'errors', 'lintErrors'))
        tests[variant] = result['tests']
    probes = sorted(c for c in CASES if c.endswith('Probe'))
    for probe in probes:
        lines = (DEST / (probe + '.log')).read_text().splitlines()
        assert 'INSTRUMENTATION_RESULT: check=PASS' in lines and lines[-1] == 'INSTRUMENTATION_CODE: -1'
    old = read('../download-cards-1.0.2/release.json')
    release = read('release.json')
    assert len(release) == 2
    assert {v['signer'] for v in release.values()} == {v['signer'] for v in old.values()}
    assert all(v['versionCode'] == 8 and not v['debuggable'] for v in release.values())
    return dict(audit=first, optimization=second, tests=tests, probes=probes, signerMatchesBuild7=True)


if __name__ == '__main__':
    print(json.dumps(verify(), indent=2))
