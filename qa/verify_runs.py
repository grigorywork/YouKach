"""Recompute the elapsed time and per-scenario statistics from raw YKRun events."""
from collections import Counter, defaultdict
from datetime import datetime
import json
from pathlib import Path
from statistics import median

SYSTEMS = ("android", "windows", "linux")


def verify_run(folder, name, system, target_ms):
    report = json.loads((folder / f"{name}.json").read_text(encoding="utf-8"))
    data = (folder / "events" / f"{name}.jsonl").read_text(encoding="utf-8")
    start, *events, end = [json.loads(line) for line in data.splitlines()]
    assert start["event"] == "start" and end["event"] == "end"
    assert start["system"] == end["system"] == report["system"] == system
    assert start["utc"] == report["started"] and end["utc"] == report["ended"]
    assert start["target_ms"] == report["target_ms"] == target_ms
    assert start["active_ms"] == start["index"] == 0
    # Event timestamps have one-second precision. Counters use a monotonic clock.
    first = datetime.fromisoformat(start["utc"])
    last = datetime.fromisoformat(end["utc"])
    assert first.tzinfo and last.tzinfo and first <= last
    assert (last - first).total_seconds() * 1000 + 1000 >= end["active_ms"]
    disk = [row["temp_free_mib"] for row in (start, *events, end) if "temp_free_mib" in row]
    if system == "android":
        assert not disk and report["temp_free_mib"] is None
    else:
        assert len(disk) == len(events) + 2
        assert report["temp_free_mib"] == dict(start=disk[0], end=disk[-1], minimum=min(disk), maximum=max(disk))
    passed, times = Counter(), Counter()
    failures, samples = [], {}
    series = defaultdict(lambda: defaultdict(list))
    active = count = 0
    previous = first
    for event in events:
        instant = datetime.fromisoformat(event["utc"])
        assert previous <= instant <= last
        previous = instant
        case = event["case"]
        assert event["system"] == system and event["index"] == count
        assert active < target_ms
        if event["event"] == "fail":
            failures.append(event)
        else:
            assert event["event"] == "pass" and event["duration_ms"] > 0
            if case not in passed:
                samples[case] = event["result"]
                assert samples[case]
            series[case]["case_ms"].append(event["duration_ms"])
            for key, value in event["measurements"].items():
                series[case][key].append(value)
            passed[case] += 1
            times[case] += event["duration_ms"]
            active += event["duration_ms"]
            count += 1
        assert event["active_ms"] == active
    assert passed == report["counts"] == end["passed"]
    assert times == report["times_ms"] and samples == report["samples"]
    assert failures == report["failures"] and Counter(f["case"] for f in failures) == end["failed"]
    assert count == report["passes"] == end["index"]
    assert active == report["successful_ms"] == end["active_ms"] and active >= target_ms
    assert series.keys() == report["distributions"].keys()
    for case, metrics in series.items():
        assert metrics.keys() == report["distributions"][case].keys()
        for key, seq in metrics.items():
            n = len(seq)
            assert report["distributions"][case][key] == dict(
                count=n, min=min(seq), median=median(seq), max=max(seq),
                p95=sorted(seq)[(95 * n - 1) // 100])
    print(f"{name}  {count} passes  {len(failures)} failed attempts  {active} ms")
    return active, first, last


def verify_phases(folder, phases, target_ms, prefix=""):
    if not __debug__:
        raise SystemExit("Run Python without -O so assertions are enabled")
    previous_end = None
    for phase in phases:
        duration, starts, ends = zip(*(verify_run(folder, f"{prefix}{phase}-{system}", system, target_ms)
                                      for system in SYSTEMS))
        assert not previous_end or min(starts) >= previous_end
        previous_end = max(ends)
        print(f"{phase}  {sum(duration)} ms")


if __name__ == "__main__":
    root = Path(__file__).resolve().parents[1]
    verify_phases(root / "verification/release-1.0", ("audit", "fixes"), 2 * 3600 * 1000)
