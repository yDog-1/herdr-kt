import os
from pathlib import Path
import select
import signal
import sys


def owned_servers(root, port, adb):
    markers = {f"{name}={value}".encode() for name, value in (
        ("ANDROID_USER_HOME", f"{root}/android"),
        ("ANDROID_AVD_HOME", f"{root}/avd"),
        ("ANDROID_ADB_SERVER_PORT", port),
    )}
    socket = f"tcp:{port}".encode()
    for proc in Path("/proc").iterdir():
        if not proc.name.isdecimal():
            continue
        pid = int(proc.name)
        try:
            if proc.stat().st_uid != os.geteuid() or not (proc / "exe").samefile(adb):
                continue
            fd = os.pidfd_open(pid)
        except (FileNotFoundError, ProcessLookupError, PermissionError):
            continue
        try:
            args = (proc / "cmdline").read_bytes().split(b"\0")
            if args[1:3] != [b"-L", socket] or args[3:5] not in (
                [b"nodaemon", b"server"], [b"fork-server", b"server"]
            ):
                continue
            if markers.issubset((proc / "environ").read_bytes().split(b"\0")):
                yield pid, fd
        except (FileNotFoundError, ProcessLookupError, PermissionError):
            continue
        finally:
            os.close(fd)


def stop(pid, fd):
    exited = select.poll()
    exited.register(fd, select.POLLIN)
    for sig in (signal.SIGTERM, signal.SIGKILL):
        try:
            signal.pidfd_send_signal(fd, sig)
        except ProcessLookupError:
            return
        if exited.poll(2000):
            return
    raise RuntimeError(f"private adb server PID {pid} did not exit")


if __name__ == "__main__":
    for pid, fd in owned_servers(*sys.argv[1:]):
        stop(pid, fd)
    for pid, _ in owned_servers(*sys.argv[1:]):
        sys.exit(f"private adb server PID {pid} still exists after cleanup")
