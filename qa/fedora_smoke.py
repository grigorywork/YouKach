"""Run as an ordinary user in an isolated X server: xvfb-run -a python3 qa/fedora_smoke.py."""

from configparser import ConfigParser
import ctypes as C
import os
from pathlib import Path
import re
import shlex
import sqlite3
import subprocess as sp
import tempfile
import time

APP = Path("/opt/youkach")
COMMAND = Path("/usr/bin/youkach")
DESKTOP = Path("/usr/share/applications/youkach.desktop")


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def run(*args, check=True):
    return sp.run(args, stdin=sp.DEVNULL, stdout=sp.PIPE, stderr=sp.DEVNULL, text=True,
                  check=check, timeout=30).stdout.strip()


def check_package():
    require(COMMAND.is_symlink() and COMMAND.samefile(APP / "YouKach"), "unexpected launcher")
    owners = run("rpm", "-qf", "--qf", "%{NAME} %{ARCH}\n", COMMAND, APP / "YouKach",
                 APP / "runtime/bin/java", DESKTOP).splitlines()
    require(len(set(owners)) == 1 and owners[0].endswith(" x86_64"), "inconsistent RPM ownership")
    run("desktop-file-validate", DESKTOP)
    entry = ConfigParser(interpolation=None)
    entry.read(DESKTOP, encoding="utf-8")
    main = entry["Desktop Entry"]
    command = shlex.split(main["Exec"])[0]
    require(main["Type"] == "Application" and command in ("youkach", str(COMMAND), str(APP / "YouKach")),
            "unexpected desktop command")
    require(not main.getboolean("Terminal", False), "desktop entry opens a terminal")


def check_tools():
    tools = APP / "bin"
    run(tools / "yt-dlp", "--ignore-config", "--version")
    run(tools / "deno", "--version")
    run(tools / "ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i", "color=s=64x48",
        "-frames:v", "1", "-c:v", "mpeg4", "local.mp4")
    size = run(tools / "ffprobe", "-v", "error", "-show_entries", "stream=width,height",
               "-of", "csv=p=0", "local.mp4")
    require(size == "64,48", "local media round trip failed")


# Xvfb has no window manager. Use the same WM_DELETE_WINDOW request a manager would
# send, rather than destroying the window with xdotool or terminating the JVM.
class ClientMessage(C.Structure):
    _fields_ = [("type", C.c_int), ("serial", C.c_ulong), ("sent", C.c_int),
                ("display", C.c_void_p), ("window", C.c_ulong), ("protocol", C.c_ulong),
                ("format", C.c_int), ("data", C.c_long * 5)]


class XEvent(C.Union):
    _fields_ = [("msg", ClientMessage), ("padding", C.c_long * 24)]


class Window:
    def __init__(self, window):
        self.id = window
        self.x = C.CDLL("libX11.so.6")
        ptr, integer, word = C.c_void_p, C.c_int, C.c_ulong
        for name, result, *args in [
            ("XOpenDisplay", ptr, C.c_char_p),
            ("XInternAtom", word, ptr, C.c_char_p, integer),
            ("XGetImage", ptr, ptr, word, integer, integer, C.c_uint, C.c_uint, word, integer),
            ("XGetPixel", word, ptr, integer, integer),
            ("XDestroyImage", integer, ptr),
            ("XSendEvent", integer, ptr, word, integer, C.c_long, C.POINTER(XEvent)),
            ("XCloseDisplay", integer, ptr),
        ]:
            function = getattr(self.x, name)
            function.restype, function.argtypes = result, args
        self.display = self.x.XOpenDisplay(None)
        require(self.display, "cannot connect to Xvfb")

    def sample(self):
        # The stage has an 820x570 minimum size. Sample in memory, never save screenshots.
        image = self.x.XGetImage(self.display, self.id, 0, 0, 800, 540, -1, 2)
        require(image, "cannot sample the application window")
        try:
            return [self.x.XGetPixel(image, x, y)
                    for y in range(10, 540, 15) for x in range(10, 800, 15)]
        finally:
            self.x.XDestroyImage(image)

    def wait_for(self, ready):
        deadline = time.monotonic() + 15
        previous = None
        while time.monotonic() < deadline:
            current = self.sample()
            if len(set(current)) >= 8 and ready(current) and previous is not None and changes(previous, current) < 10:
                return current
            previous = current
            time.sleep(.3)
        raise RuntimeError("no stable response from JavaFX")

    def request_close(self):
        event = XEvent()
        msg = event.msg
        msg.type, msg.display, msg.window, msg.format = 33, self.display, self.id, 32
        msg.protocol = self.x.XInternAtom(self.display, b"WM_PROTOCOLS", 0)
        msg.data[0] = self.x.XInternAtom(self.display, b"WM_DELETE_WINDOW", 0)
        require(self.x.XSendEvent(self.display, self.id, 0, 0, C.byref(event)), "close request failed")


def changes(before, after):
    return sum(a != b for a, b in zip(before, after))


def find_window(process):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        require(process.poll() is None, "launcher exited before showing the window")
        ids = run("xdotool", "search", "--onlyvisible", "--all", "--pid", str(process.pid),
                  "--name", "^YouKach$", check=False).splitlines()
        if ids:
            require(len(ids) == 1, "unexpected window count")
            return int(ids[0])
        time.sleep(.2)
    raise RuntimeError("YouKach window did not appear")


def check_gui():
    process = sp.Popen([COMMAND], stdin=sp.DEVNULL, stdout=sp.DEVNULL, stderr=sp.DEVNULL)
    try:
        window = find_window(process)
        proc = Path("/proc") / str(process.pid)
        require((proc / "exe").samefile(APP / "runtime/bin/java"), "unexpected JVM")
        require((proc / "cwd").samefile(APP), "launcher did not enter the application directory")
        geometry = dict(line.split("=", 1) for line in run("xdotool", "getwindowgeometry", "--shell",
                                                          str(window)).splitlines() if "=" in line)
        require(int(geometry["WIDTH"]) >= 800 and int(geometry["HEIGHT"]) >= 540, "undersized window")
        run("xdotool", "windowfocus", "--sync", str(window))
        gui = Window(window)
        try:
            home = gui.wait_for(lambda pixels: True)
            run("xdotool", "key", "ctrl+j")
            gui.wait_for(lambda pixels: changes(home, pixels) > 80)
            run("xdotool", "key", "Escape")
            gui.wait_for(lambda pixels: changes(home, pixels) < 40)
            gui.request_close()
        finally:
            gui.x.XCloseDisplay(gui.display)  # flushes the close request
        require(process.wait(timeout=15) == 0, "unclean application exit")
    finally:
        if process.poll() is None:
            process.kill()
            process.wait()


def check_database():
    file = Path(os.environ["XDG_DATA_HOME"]) / "YouKach/library.db"
    db = sqlite3.connect(file.as_uri() + "?mode=ro", uri=True)
    try:
        require(db.execute("PRAGMA quick_check").fetchall() == [("ok",)], "SQLite integrity failure")
        require(db.execute("SELECT COUNT(*) FROM jobs").fetchone() == (0,), "unexpected background jobs")
    finally:
        db.close()


def main():
    require(os.geteuid() != 0, "run without root privileges")
    display = os.environ.get("DISPLAY", "")
    require(re.fullmatch(r":\d+(\.\d+)?", display), "use a local Xvfb display")
    with tempfile.TemporaryDirectory(prefix="youkach-smoke-") as directory:
        root = Path(directory).resolve()
        work = root / "Тест запуска"
        work.mkdir()
        os.chdir(work)
        # Keep credentials, proxy settings and existing user data out of all subprocesses.
        authority = os.environ.get("XAUTHORITY", str(Path.home() / ".Xauthority"))
        os.environ.clear()
        os.environ.update(PATH="/usr/bin:/bin", DISPLAY=display, XAUTHORITY=authority,
                          LANG="C.UTF-8", NO_AT_BRIDGE="1", GDK_BACKEND="x11", DENO_NO_UPDATE_CHECK="1")
        for variable in ("HOME", "XDG_DATA_HOME", "XDG_CONFIG_HOME", "XDG_CACHE_HOME", "XDG_RUNTIME_DIR"):
            path = root / variable
            path.mkdir(mode=0o700)
            os.environ[variable] = str(path)
        for label, check in (("rpm", check_package), ("offline_tools", check_tools),
                             ("gui_navigation_exit", check_gui), ("sqlite", check_database)):
            try:
                check()
            except Exception as error:
                # Exceptions from subprocesses and providers can contain paths and private data.
                reason = str(error) if type(error) is RuntimeError else type(error).__name__
                raise SystemExit(f"FAIL {label} ({reason})") from None
            print(f"PASS {label}", flush=True)


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        raise SystemExit(f"FAIL setup ({type(error).__name__})") from None
