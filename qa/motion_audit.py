"""Four hours of successful checks, from a clean build 11 to the updated Android build.

Run against an isolated emulator. A ready file signals that the matching
debug build is installed. Remove it before changing the APK. No wall-clock
downtime or failed check contributes to the total.
"""
import argparse
import fcntl
import json
from pathlib import Path
import subprocess as sp
import sys
import time

from cycle102 import record
from timed_audit import ROOT

HOST = ('media', 'signatures', 'debug', 'formats', 'handlers', 'release', 'scale',
        'native_collections', 'social_collections', 'mail_transport', 'vk_playlist', 'container_checks')
DEVICE = ('LauncherProbe', 'InputProbe', 'QuickShareProbe', 'CatalogProbe', 'QueueProbe',
          'EngineProbe', 'FolderProbe', 'HistoryProbe', 'PlayerProbe', 'LibraryProbe')
TARGET = 4 * 60 * 60 * 1000
OUT = ROOT / 'verification' / 'motion-1.0.2'


def sample(case, build, dist, index):
    # This process runs in the selected checkout, using its own QA libraries.
    from endurance import media, formats, run, test_device, unit
    from verify_update import verify_update
    from video_sites import check_handlers
    if case.endswith('Probe'):
        assert run('adb', 'shell', 'getprop', 'ro.kernel.qemu').strip() == '1'
        package = run('adb', 'shell', 'dumpsys', 'package', 'ru.youkach.app.debug')
        assert f'versionCode={build} ' in package
        run('adb', 'shell', 'input', 'keyevent', 'KEYCODE_WAKEUP')
        run('adb', 'shell', 'wm', 'dismiss-keyguard')
        if case == 'MotionProbe':
            def scale(value):
                run('adb', 'shell', 'settings', 'put', 'global', 'animator_duration_scale', value)
            original = run('adb', 'shell', 'settings', 'get', 'global', 'animator_duration_scale').strip()
            results = {}
            try:
                for value in ('0', '1'):
                    scale(value)
                    data = test_device(case, timeout=780)
                    assert data['enabled'] == ('true' if value == '1' else 'false')
                    results[value] = data
            finally:
                if original == 'null':
                    run('adb', 'shell', 'settings', 'delete', 'global', 'animator_duration_scale')
                else:
                    scale(original)
            return results
        return test_device(case, timeout=1600)
    if case == 'signatures':
        actual = verify_update(dist)
        version = 'lenta' if build == 11 else 'motion'
        assert actual == json.loads((ROOT / f'verification/{version}-1.0.2/release.json').read_text())
        return {key: value['sha256'] for key, value in actual.items()}
    if case == 'media':
        return media(index)
    if case == 'formats':
        return formats()
    if case == 'handlers':
        return check_handlers()
    if case in ('debug', 'release'):
        return unit(case)
    if case == 'scale':
        count = (1000, 5000, 10000, 25000, 50000)[index % 5]
        data = json.loads(run('bash', 'qa/measure.sh', str(count), '15'))
        assert data['parse_rows']['result'] == data['parse_links']['result'] == count
        return dict(rows=count)
    assert case in HOST
    data = json.loads(run(sys.executable, f'qa/{case}.py', timeout=420))
    assert data
    return dict(checked=list(data))


def audit(args):
    control = args.control.resolve()
    OUT.mkdir(exist_ok=True, parents=True)
    control.mkdir(exist_ok=True, parents=True)
    with (OUT / 'audit.jsonl').open('a+') as log:
        fcntl.flock(log, fcntl.LOCK_EX | fcntl.LOCK_NB)
        log.seek(0)
        events = [json.loads(e) for e in log if e.strip()]
        if events and events[-1]['action'] == 'end':
            return
        done = [e for e in events if e['action'] == 'pass']
        active = sum(row['time_ms'] for row in done)
        mandatory = set(HOST + DEVICE + ('MotionProbe',))
        pending = mandatory - {row['name'] for row in done if row['build'] == 12}
        record(log, action='resume' if events else 'start', active_ms=active, target_ms=TARGET)
        while active < TARGET or pending:
            if (control / 'pause').exists():
                record(log, action='pause', active_ms=active)
                return
            build = 12 if (control / 'candidate').is_file() else 11
            src = ROOT if build == 12 else args.baseline.resolve()
            dist = args.dist.resolve() / f'1.0.2-r{build-2}'
            cases = HOST
            if (control / f'device-{build}').is_file():
                cases += DEVICE
                if build == 12:
                    cases += ('MotionProbe',)
            if active >= TARGET and not pending.intersection(cases):
                raise RuntimeError('Updated emulator and signed builds required')
            counts = {name: 0 for name in cases}
            for row in done:
                if row['build'] == build and row['name'] in counts:
                    counts[row['name']] += 1
            case = min(counts, key=counts.get)
            i = len(done)
            cmd = [sys.executable, 'qa/motion_audit.py', 'sample', case, str(build), str(dist), str(counts[case])]
            start = time.monotonic_ns()
            try:
                reply = sp.check_output(cmd, cwd=src, text=True, timeout=1900)
                data = json.loads(reply)
            except Exception:
                record(log, action='fail', index=i, build=build, name=case, active_ms=active)
                raise
            duration = (time.monotonic_ns() - start) // 1_000_000
            active += duration
            row = dict(action='pass', index=i, build=build, name=case,
                       time_ms=duration, active_ms=active, result=data)
            record(log, **row)
            done.append(row)
            if build == 12:
                pending.discard(case)
        record(log, action='end', active_ms=active, target_ms=TARGET)


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('Python assertions must be enabled')
    if sys.argv[1:2] == ['sample']:
        print(json.dumps(sample(sys.argv[2], int(sys.argv[3]), Path(sys.argv[4]), int(sys.argv[5]))))
    else:
        parser = argparse.ArgumentParser(description=__doc__)
        for arg in ('baseline', 'dist', 'control'):
            parser.add_argument(arg, type=Path)
        audit(parser.parse_args())
