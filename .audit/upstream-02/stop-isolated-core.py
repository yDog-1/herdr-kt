#!/usr/bin/env python3
import os
import signal
import sys
import time
from pathlib import Path

binary = os.path.realpath(sys.argv[1])
session = f"HC_SESSION={sys.argv[2]}".encode()

def matching_pids():
    matches = []
    for entry in Path("/proc").iterdir():
        if not entry.name.isdecimal():
            continue
        try:
            if os.path.realpath(entry / "exe") != binary:
                continue
            if session in (entry / "environ").read_bytes().split(b"\0"):
                matches.append(int(entry.name))
        except (FileNotFoundError, PermissionError, ProcessLookupError):
            continue
    return matches

pids = matching_pids()
for pid in pids:
    try:
        os.kill(pid, signal.SIGTERM)
    except ProcessLookupError:
        pass

deadline = time.monotonic() + 2
while time.monotonic() < deadline and any(Path(f"/proc/{pid}").exists() for pid in pids):
    time.sleep(0.05)

for pid in pids:
    if Path(f"/proc/{pid}").exists():
        try:
            os.kill(pid, signal.SIGKILL)
        except ProcessLookupError:
            pass

remaining = matching_pids()
if remaining:
    print(f"could not stop isolated Core processes: {remaining}", file=sys.stderr)
    raise SystemExit(1)
