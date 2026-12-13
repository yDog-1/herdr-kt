#!/usr/bin/env python3
"""Throwaway probe: observe pinned Core RESIZE, FOCUS and FACTS behaviour on attach streams."""
import json
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import select

BIN = "/tmp/herdr-core-official-0123.V2SilE/herdr-core"

DATA, CREDIT, CLOSE, RESIZE, FOCUS, FACTS = 0, 1, 2, 3, 4, 5


def frame(channel, kind, payload=b""):
    return struct.pack("<IBI", channel, kind, len(payload)) + payload


def read_exact(f, n, timeout):
    out = b""
    deadline = time.monotonic() + timeout
    while len(out) < n:
        r, _, _ = select.select([f], [], [], max(0, deadline - time.monotonic()))
        if not r:
            raise TimeoutError(f"want {n} bytes, have {len(out)}")
        chunk = os.read(f.fileno(), n - len(out))
        if not chunk:
            raise EOFError(f"eof after {len(out)} of {n}")
        out += chunk
    return out


def read_frame(f, timeout):
    header = read_exact(f, 9, timeout)
    channel, kind, length = struct.unpack("<IBI", header)
    payload = read_exact(f, length, timeout) if length else b""
    return channel, kind, payload


class Conn:
    def __init__(self, process):
        self.p = process
        self.out = process.stdout
        self.next_id = 1

    def call(self, method, params, timeout=10):
        request_id = self.next_id
        self.next_id += 1
        message = {"jsonrpc": "2.0", "id": request_id, "method": method, "params": params}
        self.p.stdin.write(frame(0, DATA, json.dumps(message).encode()))
        self.p.stdin.flush()
        while True:
            channel, kind, payload = read_frame(self.out, timeout)
            if channel == 0 and kind == DATA:
                reply = json.loads(payload)
                if reply.get("id") == request_id:
                    if "error" in reply:
                        raise RuntimeError(f"{method}: {reply['error']}")
                    return reply["result"]
                continue
            print(f"  (while waiting for {method}: ch={channel} kind={kind} {payload[:80]!r})", file=sys.stderr)

    def send(self, channel, kind, payload=b""):
        self.p.stdin.write(frame(channel, kind, payload))
        self.p.stdin.flush()

    def drain(self, channel, seconds=0.5):
        events = []
        deadline = time.monotonic() + seconds
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                return events
            try:
                got, kind, payload = read_frame(self.out, remaining)
            except TimeoutError:
                return events
            events.append((got, kind, payload))
            if got == channel and kind == CLOSE:
                return events

    def read_until(self, channel, wanted, seconds=10):
        out = b""
        deadline = time.monotonic() + seconds
        while wanted not in out:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError(f"{wanted!r} not seen; got {out!r}")
            got, kind, payload = read_frame(self.out, remaining)
            if got != channel:
                print(f"  (other frame while reading {wanted!r}: ch={got} kind={kind})", file=sys.stderr)
                continue
            if kind == DATA:
                out += payload
            elif kind == RESIZE:
                cols, rows = struct.unpack("<HH", payload)
                print(f"  RESIZE {cols}x{rows}", file=sys.stderr)
            elif kind == CLOSE:
                raise RuntimeError(f"closed while reading {wanted!r}: {payload!r}")
        return out


def size_of(conn, terminal):
    record = conn.call("terminal.get", {"terminal": terminal})
    return record["cols"], record["rows"]


def main():
    root = tempfile.mkdtemp(prefix="probe-term-", dir="/tmp")
    env = {
        "PATH": "/usr/bin:/bin",
        "HOME": f"{root}/home",
        "XDG_RUNTIME_DIR": f"{root}/run",
        "XDG_STATE_HOME": f"{root}/state",
        "XDG_CONFIG_HOME": f"{root}/config",
        "XDG_CACHE_HOME": f"{root}/cache",
        "XDG_DATA_HOME": f"{root}/data",
        "TMPDIR": "/tmp",
        "LANG": "C.UTF-8",
        "HC_SESSION": "probe-term-" + os.urandom(8).hex(),
    }
    for d in ("home", "run", "state", "config", "cache", "data"):
        os.makedirs(f"{root}/{d}", mode=0o700)
    print("session", env["HC_SESSION"], "root", root, file=sys.stderr)
    subprocess.run([BIN, "server", "start"], env=env, check=True, capture_output=True)
    p = None
    try:
        p = subprocess.Popen(
            [BIN, "connect"], env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE
        )
        conn = Conn(p)
        p.stdin.write(b'{"jsonrpc":"2.0","id":1,"method":"hello","params":{"framed":true}}\n')
        p.stdin.flush()
        hello = json.loads(conn.out.readline())["result"]
        print("hello features", hello.get("features"), file=sys.stderr)

        print("\n=== A: resize from an active viewer ===", file=sys.stderr)
        run = conn.call("terminal.run", {"argv": ["sh", "-c", "printf 'ready'; read line"], "size": {"cols": 80, "rows": 24}})
        terminal = run["address"]
        print("terminal", terminal, "size", size_of(conn, terminal), file=sys.stderr)
        active = conn.call(
            "terminal.attach",
            {"cols": 80, "rows": 24, "terminal": terminal, "resize_notifications": True},
        )
        print("active attach", {k: v for k, v in active.items() if k != "terminal"}, file=sys.stderr)
        conn.read_until(active["channel"], b"ready")
        conn.send(active["channel"], RESIZE, struct.pack("<HH", 100, 40))
        time.sleep(0.4)
        print("size after viewer RESIZE:", size_of(conn, terminal), file=sys.stderr)

        print("\n=== B: observer RESIZE before repaint ===", file=sys.stderr)
        observer = conn.call(
            "terminal.attach",
            {"cols": 80, "rows": 24, "terminal": terminal, "observe": True, "resize_notifications": True},
        )
        print("observer attach", {k: v for k, v in observer.items() if k != "terminal"}, file=sys.stderr)
        time.sleep(0.6)
        events = conn.drain(observer["channel"], 1.0)
        print("observer frames:", [(ch, kind, len(payload)) for ch, kind, payload in events], file=sys.stderr)
        conn.send(active["channel"], RESIZE, struct.pack("<HH", 90, 30))
        time.sleep(0.6)
        events = conn.drain(observer["channel"], 1.0)
        print("observer frames after resize:", [(ch, kind, len(payload)) for ch, kind, payload in events], file=sys.stderr)
        print("size after second resize:", size_of(conn, terminal), file=sys.stderr)

        print("\n=== C: focus makes an older viewer the size leader ===", file=sys.stderr)
        second = conn.call("terminal.attach", {"cols": 120, "rows": 50, "terminal": terminal})
        print("second attach channel", second["channel"], "size", size_of(conn, terminal), file=sys.stderr)
        conn.send(active["channel"], FOCUS, b"\x01")
        time.sleep(0.4)
        print("size after first viewer focus(1):", size_of(conn, terminal), file=sys.stderr)
        conn.send(active["channel"], FOCUS, b"\x00")
        time.sleep(0.4)
        print("size after focus(0):", size_of(conn, terminal), file=sys.stderr)

        print("\n=== D: FOCUS reaches a program that reports focus (mode 1004) ===", file=sys.stderr)
        run = conn.call(
            "terminal.run",
            {
                "argv": ["sh", "-c", "printf '\\033[?1004h'; printf 'ready'; IFS= read -r -n 6 v; printf '|%s|' \"$v\""],
                "size": {"cols": 80, "rows": 24},
            },
        )
        focus_terminal = run["address"]
        focused = conn.call("terminal.attach", {"cols": 80, "rows": 24, "terminal": focus_terminal})
        conn.read_until(focused["channel"], b"ready")
        conn.send(focused["channel"], FOCUS, b"\x01")
        conn.send(focused["channel"], FOCUS, b"\x00")
        seen = conn.read_until(focused["channel"], b"\x1b[I\x1b[O|", 5)
        print("focus-report bytes:", seen[-24:], file=sys.stderr)

        print("\n=== E: FACTS supply the answers to display queries ===", file=sys.stderr)
        run = conn.call(
            "terminal.run",
            {
                "argv": [
                    "sh",
                    "-c",
                    "printf '|ready|'; IFS= read -r -n 1 go; "
                    "printf '\\033]10;?\\007\\033]11;?\\007\\033]12;?\\007\\033[16t'; "
                    "IFS= read -r -n 81 reply; printf '|%s|' \"$reply\"",
                ],
                "size": {"cols": 80, "rows": 24},
            },
        )
        facts_terminal = run["address"]
        facts = conn.call("terminal.attach", {"cols": 80, "rows": 24, "terminal": facts_terminal})
        conn.read_until(facts["channel"], b"|ready|")
        conn.send(facts["channel"], FACTS, json.dumps({"bg": "#112233", "fg": "#445566", "cursor": "#778899", "cell": [7, 14]}).encode())
        conn.send(facts["channel"], DATA, b"g")
        time.sleep(0.5)
        after = conn.drain(facts["channel"], 1.5)
        print("answers after FACTS:", [(ch, kind, payload[-100:]) for ch, kind, payload in after], file=sys.stderr)

        print("\n=== F: detach ===", file=sys.stderr)
        conn.send(active["channel"], CLOSE)
        time.sleep(0.4)
        events = conn.drain(active["channel"], 1.0)
        print("frames after detach:", [(ch, kind, payload[:80]) for ch, kind, payload in events], file=sys.stderr)
    finally:
        if p is not None:
            p.stdin.close()
            try:
                p.wait(timeout=5)
            except subprocess.TimeoutExpired:
                p.kill()
        subprocess.run([BIN, "server", "stop"], env=env, check=False, capture_output=True)
        shutil.rmtree(root, ignore_errors=True)


main()
