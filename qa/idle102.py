"""Measure a settled home screen or background process on the isolated Android test emulator."""
import argparse
import json
import re
import subprocess as sp
import time

PACKAGE = "ru.youkach.app"

def shell(command):
    return sp.check_output(["adb", "shell", command], text=True, timeout=45).strip()

def number(pattern, data):
    return int(re.search(pattern, data).group(1))

def snapshot(pid, background):
    assert shell("pidof " + PACKAGE) == pid
    focus = shell("dumpsys window | grep mCurrentFocus")
    assert ("MainActivity" in focus and PACKAGE in focus) if not background else PACKAGE not in focus
    gfx = shell("dumpsys gfxinfo " + PACKAGE)
    mem = shell("dumpsys meminfo " + PACKAGE)
    service = shell("dumpsys activity services " + PACKAGE)
    power = shell("dumpsys power")
    # /proc/PID/stat fields 14 and 15, after the process name in parentheses.
    stat = shell(f"cat /proc/{pid}/stat").rsplit(")", 1)[1].split()
    return dict(cpu_ticks=int(stat[11]) + int(stat[12]),
                total_frames=number(r"Total frames rendered: (\d+)", gfx),
                janky_frames=number(r"Janky frames: (\d+)", gfx),
                java_heap_kb=number(r"Java Heap:\s+(\d+)", mem),
                native_heap_kb=number(r"Native Heap:\s+(\d+)", mem),
                code_kb=number(r"Code:\s+(\d+)", mem),
                pss_kb=number(r"TOTAL PSS:\s+(\d+)", mem),
                transfer_service="TransferService" in service,
                named_wake_lock=any(PACKAGE in line and "WAKE_LOCK" in line for line in power.splitlines()))

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--background", action="store_true", help="Expect the emulator home screen to be in front")
    args = parser.parse_args()
    assert shell("getprop ro.kernel.qemu") == "1"
    package = shell("dumpsys package " + PACKAGE)
    pid = shell("pidof " + PACKAGE)
    assert pid.isdecimal()
    ticks = int(shell("getconf CLK_TCK"))
    first = snapshot(pid, args.background)
    start = time.monotonic()
    time.sleep(60)
    last = snapshot(pid, args.background)
    elapsed = time.monotonic() - start
    print(json.dumps(dict(android=shell("getprop ro.build.version.release"),
              emulator=True,background=args.background,version_code=number(r"versionCode=(\d+)",package),
              seconds=round(elapsed,2),ticks_per_second=ticks,before=first,after=last,
              cpu_ms=round((last["cpu_ticks"] - first["cpu_ticks"])*1000/ticks),
              rendered=last["total_frames"] - first["total_frames"],
              janky=last["janky_frames"] - first["janky_frames"]),indent=2))
    assert last["total_frames"] >= first["total_frames"]
    assert not last["transfer_service"] and not last["named_wake_lock"]

if __name__ == "__main__":
    main()
