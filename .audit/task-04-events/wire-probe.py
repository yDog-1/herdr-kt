#!/usr/bin/env python3
"""Drive the pinned official Core directly and record the event-stream wire shapes.

Written for EVENT-01 evidence. Uses only the standard library, an isolated HC_SESSION and
XDG tree under /tmp, and a 1 s heartbeat so the run is short. Stops the server it started.
"""

import json
import os
import secrets
import shutil
import struct
import select
import subprocess
import sys
import tempfile
import time

BINARY = os.environ.get("HERDR_CORE_EXECUTABLE", "/tmp/herdr-core-official-0123.V2SilE/herdr-core")
DATA, CREDIT, CLOSE = 0, 1, 2


def frame(channel, kind, payload):
    return struct.pack("<IBI", channel, kind, len(payload)) + payload


def client_frame(channel, kind, payload=b""):
    return frame(channel, kind, payload)


class Frames:
    """Reads frames off a pipe that has already switched to framed mode."""

    def __init__(self, fd):
        self.fd = fd
        self.buffer = b""

    def _fill(self, size, deadline):
        while len(self.buffer) < size:
            remaining = deadline - time.monotonic()
            if remaining <= 0 or not select.select([self.fd], [], [], remaining)[0]:
                raise TimeoutError("no frame before the deadline")
            chunk = os.read(self.fd, 65536)
            if not chunk:
                raise EOFError("core closed the connection")
            self.buffer += chunk

    def next(self, deadline):
        self._fill(9, deadline)
        channel, kind, length = struct.unpack("<IBI", self.buffer[:9])
        self._fill(9 + length, deadline)
        payload = self.buffer[9 : 9 + length]
        self.buffer = self.buffer[9 + length :]
        return channel, kind, payload


def read_line(fd):
    data = b""
    while not data.endswith(b"\n"):
        byte = os.read(fd, 1)
        if not byte:
            raise EOFError("core closed the connection")
        data += byte
    return json.loads(data)


def request(fd, request_id, method, params):
    os.write(fd, (json.dumps({"jsonrpc": "2.0", "id": request_id, "method": method, "params": params}) + "\n").encode())


def framed_request(fd, request_id, method, params):
    line = json.dumps({"jsonrpc": "2.0", "id": request_id, "method": method, "params": params})
    os.write(fd, frame(0, DATA, line.encode()))


def main():
    root = tempfile.mkdtemp(prefix="herdr-events-probe-", dir="/tmp")
    for name in ("home", "run", "state", "config", "cache", "data"):
        os.mkdir(os.path.join(root, name), 0o700)
    env = {
        "PATH": "/run/current-system/sw/bin:/usr/bin:/bin",
        "HOME": os.path.join(root, "home"),
        "XDG_RUNTIME_DIR": os.path.join(root, "run"),
        "XDG_STATE_HOME": os.path.join(root, "state"),
        "XDG_CONFIG_HOME": os.path.join(root, "config"),
        "XDG_CACHE_HOME": os.path.join(root, "cache"),
        "XDG_DATA_HOME": os.path.join(root, "data"),
        "HC_SESSION": "evt-probe-" + secrets.token_hex(8),
        "HC_HEARTBEAT_MS": "1000",
        "LANG": "C.UTF-8",
    }
    print("root", root)
    print("session", env["HC_SESSION"])
    print("binary", BINARY)
    print("version", subprocess.run([BINARY, "--version"], env=env, capture_output=True, text=True).stdout.strip())
    started = subprocess.run([BINARY, "server", "start"], env=env, capture_output=True, text=True)
    server_pid = json.loads(started.stdout)["pid"]
    print("server start", started.returncode, "pid", server_pid)
    client = subprocess.Popen([BINARY, "connect"], env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    fd = client.stdout.fileno()
    try:
        request(client.stdin.fileno(), 1, "hello", {"framed": True})
        hello = read_line(fd)
        print("hello", json.dumps(hello))
        frames = Frames(fd)

        framed_request(client.stdin.fileno(), 2, "events.subscribe", {"docs": ["probe-doc"]})
        channel, kind, payload = frames.next(time.monotonic() + 5)
        reply = json.loads(payload)["result"]
        print("subscribe", json.dumps(reply))
        event_channel = reply["channel"]

        framed_request(client.stdin.fileno(), 3, "terminal.run", {"argv": ["sh", "-c", "sleep 30"], "name": "probe"})
        framed_request(client.stdin.fileno(), 4, "doc.set", {"name": "probe-doc", "value": {"n": 1}, "version": 0})

        deadline = time.monotonic() + 6
        seen = {"event": 0, "heartbeat": 0, "other": []}
        events = []
        while time.monotonic() < deadline:
            try:
                channel, kind, payload = frames.next(deadline)
            except TimeoutError as error:
                print("read", error)
                break
            if kind == CREDIT or kind == CLOSE:
                print("frame", channel, kind, payload[:120])
                continue
            message = json.loads(payload)
            method = message.get("method")
            if method == "event":
                seen["event"] += 1
                events.append(message["params"])
                print("event", json.dumps(message))
            elif method == "heartbeat":
                seen["heartbeat"] += 1
                print("heartbeat", json.dumps(message))
            else:
                seen["other"].append(method)
                print("message", json.dumps(message))
            if seen["event"] >= 3 and seen["heartbeat"] >= 1:
                break

        sequences = [event["seq"] for event in events]
        print("event sequences", sequences, "strictly rising", sequences == sorted(set(sequences)))
        print("heartbeat count", seen["heartbeat"], "other", seen["other"])
        types = sorted({event["type"] for event in events})
        print("event types seen", types)
        os.write(client.stdin.fileno(), client_frame(event_channel, CREDIT, struct.pack("<I", 0)))
        os.write(client.stdin.fileno(), client_frame(event_channel, CLOSE))
        print("sent credit and close on", event_channel)
    finally:
        client.terminate()
        client.wait(timeout=5)
        stopped = subprocess.run([BINARY, "server", "stop"], env=env, capture_output=True, text=True)
        print("server stop", stopped.returncode, stopped.stdout.strip(), stopped.stderr.strip())
        # Any CLI command starts a core when none runs, so prove the started pid is gone by its pid
        # instead of asking the CLI again.
        for _ in range(50):
            if not os.path.exists(f"/proc/{server_pid}"):
                break
            time.sleep(0.1)
        print("server pid", server_pid, "exited", not os.path.exists(f"/proc/{server_pid}"))
        shutil.rmtree(root)
        print("removed", root, "exists", os.path.exists(root))
    return 0


if __name__ == "__main__":
    sys.exit(main())
