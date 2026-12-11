#!/usr/bin/env python3
import json
import os
import signal
import subprocess
import sys
import time
from pathlib import Path

args = sys.argv[1:]
log = Path(os.environ["FAKE_LOG"])

def record(value):
    with log.open("a") as output:
        output.write(value + "\n")


def record_session(value):
    with Path(str(log) + ".sessions").open("a") as output:
        output.write(f"{value}={os.environ.get('HC_SESSION', '<unset>')}\n")

if args == ["--version"]:
    print(os.environ.get("FAKE_VERSION", "hc 0.1.23"))
elif args == ["server", "start"]:
    record("start")
    record_session("start")
    if os.environ.get("FAKE_START_FAIL") == "1":
        raise SystemExit("simulated partial start failure")
    child = subprocess.Popen(
        [sys.executable, str(Path(__file__).resolve()), "serve-owned"],
        env=os.environ.copy(),
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    Path(os.environ["FAKE_PID"]).write_text(str(child.pid))
elif args == ["server", "stop"]:
    record("stop")
    pid = int(Path(os.environ["FAKE_PID"]).read_text())
    os.kill(pid, signal.SIGTERM)
    if os.environ.get("FAKE_STOP_FAIL") == "1":
        raise SystemExit("simulated stop failure")
elif args == ["connect"]:
    request = json.loads(sys.stdin.readline())
    if request.get("jsonrpc") != "2.0":
        raise SystemExit("invalid JSON-RPC request")
    if request.get("method") == "hello":
        record("hello")
        if os.environ.get("FAKE_READY") == "1":
            print(json.dumps({
                "jsonrpc": "2.0",
                "id": request["id"],
                "result": {"version": "0.1.23", "generation": 1, "framed": False},
            }), flush=True)
    elif request.get("method") == "server.status":
        record("status")
        record_session("status")
        print(json.dumps({"jsonrpc": "2.0", "id": request["id"], "result": {"pid": int(Path(os.environ["FAKE_PID"]).read_text())}}), flush=True)
    else:
        raise SystemExit("unsupported RPC: " + request.get("method", ""))
elif args == ["work"]:
    record("work")
    for name in ("HC_SOCKET", "HC_SESSION", "HOME", "XDG_CONFIG_HOME", "XDG_STATE_HOME", "XDG_RUNTIME_DIR", "PATH", "HERDR_CORE_EXECUTABLE"):
        print(f"{name}={os.environ.get(name, '<unset>')}")
elif args == ["hang"]:
    record("hang")
    time.sleep(60)
elif args == ["serve-owned"]:
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    while True:
        signal.pause()
elif args == ["serve"]:
    Path(os.environ["FAKE_UNRELATED_LOG"]).write_text("unrelated-alive\n")
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    while True:
        signal.pause()
else:
    raise SystemExit("unsupported fake command: " + repr(args))
