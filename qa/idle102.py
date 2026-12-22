"""Measure a settled, foreground home screen on the isolated Android test emulator."""
import json
import re
import subprocess as sp
import time

PACKAGE = "ru.youkach.app"

def shell(command):
    return sp.check_output(["adb", "shell", command], text=True, timeout=45).strip()

def number(pattern, data):
    return int(re.search(pattern, data).group(1))

def snapshot(pid):
    assert shell("pidof " + PACKAGE) == pid
    assert PACKAGE + ".MainActivity" in shell("dumpsys window | grep mCurrentFocus")
    gfx = shell("dumpsys gfxinfo " + PACKAGE)
    mem = shell("dumpsys meminfo " + PACKAGE)
    service = shell("dumpsys activity services " + PACKAGE)
    power = shell("dumpsys power")
    # /proc/PID/stat fields 14 and 15, after the process name in parentheses.
    stat = shell(f"cat /proc/{pid}/stat").rsplit(")", 1)[1].split()
    return dict(cpu_ticks=int(stat[11]) + int(stat[12]),
                total_frames=number(r"Total frames rendered: (\d+)", gfx),
                janky_frames=number(r"Janky frames: (\d+)", gfx),
                pss_kb=number(r"TOTAL PSS:\s+(\d+)", mem),
                transfer_service="TransferService" in service,
                named_wake_lock=any(PACKAGE in line and "WAKE_LOCK" in line for line in power.splitlines()))

def main():
    assert shell("getprop ro.kernel.qemu") == "1"
    package = shell("dumpsys package " + PACKAGE)
    pid = shell("pidof " + PACKAGE)
    assert pid.isdecimal()
    ticks = int(shell("getconf CLK_TCK"))
    first = snapshot(pid)
    start = time.monotonic()
    time.sleep(60)
    last = snapshot(pid)
    elapsed = time.monotonic() - start
    print(json.dumps(dict(android=shell("getprop ro.build.version.release"),
              emulator=True,version_code=number(r"versionCode=(\d+)",package),
              seconds=round(elapsed,2),ticks_per_second=ticks,before=first,after=last,
              cpu_ms=round((last["cpu_ticks"] - first["cpu_ticks"])*1000/ticks),
              rendered=last["total_frames"] - first["total_frames"],
              janky=last["janky_frames"] - first["janky_frames"]),indent=2))
    assert last["total_frames"] >= first["total_frames"]
    assert not last["transfer_service"] and not last["named_wake_lock"]

if __name__ == "__main__":
    main()
