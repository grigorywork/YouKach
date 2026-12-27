"""Validate the serial audit log and summarize successful time for each APK separately."""
from collections import Counter
import json
from pathlib import Path
from motion_audit import DEVICE, HOST, OUT, TARGET


def report(folder: Path):
    events = [json.loads(line) for line in (folder / 'audit.jsonl').read_text().splitlines() if line.strip()]
    assert events[0]['action'] == 'start' and events[-1]['action'] == 'end'
    assert events[0]['target_ms'] == events[-1]['target_ms'] == TARGET
    assert sum(e['action'] == 'end' for e in events) == 1
    elapsed = 0
    passed = 0
    counts = {11: Counter(), 12: Counter()}
    times = Counter()
    failures = []
    remaining = set()
    builds = {11: 'lenta-1.0.2', 12: 'motion-1.0.2'}
    hashes = {}
    for build, name in builds.items():
        binaries = json.loads((folder.parent / name / 'release.json').read_text())
        assert len(binaries) == 2 and all(r['versionCode'] == build for r in binaries.values())
        hashes[build] = {key: data['sha256'] for key, data in binaries.items()}

    for event in events:
        action = event['action']
        assert action in ('start', 'resume', 'pause', 'end', 'fail', 'pass')
        if action in ('pass', 'fail'):
            build = event['build']
            case = event['name']
            assert event['index'] == passed and build in builds
            if action == 'fail':
                failures.append([build, case, event['utc']])
                remaining.add((build, case))
            else:
                result = event['result']
                assert event['time_ms'] > 0
                if case == 'signatures':
                    assert result == hashes[build]
                elif case in ('debug', 'release'):
                    expected = json.loads((folder.parent / builds[build] / f'{case}-tests.json').read_text())
                    assert result['tests'] == expected['tests'] and expected['tests'] > 0
                elif case == 'MotionProbe':
                    for scale in ('0', '1'):
                        entry = result[scale]
                        assert entry['check'] == 'PASS' and entry['draft'] == 'PASS'
                        assert entry['enabled'] == ('true' if scale == '1' else 'false')
                        assert int(entry['restoredRow']) > 0 and int(entry['reversals']) == 12
                elif case.endswith('Probe'):
                    assert result['check'] == 'PASS'
                counts[build][case] += 1
                times[build] += event['time_ms']
                elapsed += event['time_ms']
                passed += 1
                remaining.discard((build, case))
        assert event['active_ms'] == elapsed
    assert not remaining, remaining
    assert elapsed >= TARGET
    assert set(counts[12]) == set(HOST + DEVICE + ('MotionProbe',))
    return dict(start=events[0]['utc'], end=events[-1]['utc'], target_ms=TARGET,
                active_ms=elapsed, passed=passed, failed_attempts=failures,
                active_ms_by_build=times, passed_by_build=counts)


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('Python assertions must be enabled')
    print(json.dumps(report(OUT), indent=2, ensure_ascii=False))
