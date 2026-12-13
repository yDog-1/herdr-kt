#!/usr/bin/env python3
"""Drive the pinned official Core to record EVENT-02 wire facts.

Facts recorded, each printed with the observation that establishes it:

1. Plain mode after `events.subscribe` carries notifications only: a request line sent after the
   subscribe reply gets no reply, while `event`/`heartbeat` notifications keep arriving.
2. Framed mode: an `events.subscribe` channel answer to this client's CLOSE is an empty CLOSE, and
   channel 0 keeps answering calls while the subscription is live.
3. A restart ends the old connection (EOF) and the new process restarts `seq`, so a fresh
   `events.subscribe` snapshot is the only way to resynchronize.

Uses only the standard library, an isolated HC_SESSION and XDG tree under /tmp, and a 1 s
heartbeat. Stops the server it started and removes its tree.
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


def frame(channel, kind, payload=b""):
    return struct.pack("<IBI", channel, kind, len(payload)) + payload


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


def read_line(fd, deadline):
    data = b""
    while not data.endswith(b"\n"):
        remaining = deadline - time.monotonic()
        if remaining <= 0 or not select.select([fd], [], [], remaining)[0]:
            raise TimeoutError("no line before the deadline")
        byte = os.read(fd, 1)
        if not byte:
            raise EOFError("core closed the connection")
        data += byte
    return json.loads(data)


def request(fd, request_id, method, params):
    line = json.dumps({"jsonrpc": "2.0", "id": request_id, "method": method, "params": params})
    os.write(fd, (line + "\n").encode())


def framed_request(fd, request_id, method, params):
    line = json.dumps({"jsonrpc": "2.0", "id": request_id, "method": method, "params": params})
    os.write(fd, frame(0, DATA, line.encode()))


def main():
    root = tempfile.mkdtemp(prefix="herdr-events02-probe-", dir="/tmp")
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
        "HC_SESSION": "evt02-probe-" + secrets.token_hex(8),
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
    plain = subprocess.Popen([BINARY, "connect"], env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    other = subprocess.Popen([BINARY, "connect"], env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    framed = subprocess.Popen([BINARY, "connect"], env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    try:
        # 1. Plain mode: the connection carries notifications only after events.subscribe.
        plain_fd = plain.stdout.fileno()
        request(plain.stdin.fileno(), 1, "hello", {})
        print("plain hello framed", read_line(plain_fd, time.monotonic() + 5)["result"]["framed"])
        request(plain.stdin.fileno(), 2, "events.subscribe", {})
        plain_snapshot = read_line(plain_fd, time.monotonic() + 5)["result"]
        print("plain subscribe result", json.dumps(plain_snapshot))
        print("plain subscribe channel field", repr(plain_snapshot.get("channel", "<absent>")))
        request(plain.stdin.fileno(), 3, "terminal.list", {})
        request(other.stdin.fileno(), 1, "terminal.run", {"argv": ["sh", "-c", "sleep 30"]})
        run_reply = read_line(other.stdout.fileno(), time.monotonic() + 10)
        print("run on the other connection", json.dumps(run_reply.get("result", run_reply.get("error"))))
        address = run_reply["result"]["address"]
        deadline = time.monotonic() + 3
        saw_call_reply = False
        notifications = []
        while time.monotonic() < deadline:
            try:
                line = read_line(plain_fd, deadline)
            except TimeoutError:
                break
            if "id" in line:
                saw_call_reply = saw_call_reply or line["id"] == 3
                print("plain line with id", json.dumps(line))
            else:
                notifications.append(line.get("method"))
                if line.get("method") == "event":
                    print("plain notification", json.dumps(line))
        print("plain reply to the call sent after subscribe", saw_call_reply)
        print("plain notifications after the call", sorted(set(notifications)))

        # 2. Framed mode: channel 0 keeps answering, and the event channel answers CLOSE empty.
        framed_fd = framed.stdout.fileno()
        request(framed.stdin.fileno(), 1, "hello", {"framed": True})
        print("framed hello framed", read_line(framed_fd, time.monotonic() + 5)["result"]["framed"])
        frames = Frames(framed_fd)
        framed_request(framed.stdin.fileno(), 2, "events.subscribe", {"terminal": address})
        channel, kind, payload = frames.next(time.monotonic() + 5)
        framed_snapshot = json.loads(payload)["result"]
        print("framed subscribe result", json.dumps(framed_snapshot))
        event_channel = framed_snapshot["channel"]
        framed_request(framed.stdin.fileno(), 3, "terminal.list", {})
        listed = None
        while listed is None:
            channel, kind, payload = frames.next(time.monotonic() + 5)
            message = json.loads(payload)
            if message.get("id") == 3:
                listed = message
                print("framed call reply beside the subscription", json.dumps(listed))
        os.write(framed.stdin.fileno(), frame(event_channel, CLOSE))
        echo = None
        deadline = time.monotonic() + 5
        while echo is None:
            channel, kind, payload = frames.next(deadline)
            if channel == event_channel and kind == CLOSE:
                echo = payload
                print("event channel close echo", repr(payload))

        # 3. A restart ends this connection and the new process restarts seq.
        framed_request(framed.stdin.fileno(), 4, "doc.set", {"name": "probe", "value": 1, "version": 0})
        before = None
        deadline = time.monotonic() + 5
        while before is None:
            channel, kind, payload = frames.next(deadline)
            message = json.loads(payload)
            if message.get("id") == 4:
                before = framed_snapshot["seq"]
        print("snapshot seq before restart", before)
        restarted = subprocess.run([BINARY, "server", "restart"], env=env, capture_output=True, text=True)
        print("server restart", restarted.returncode, restarted.stdout.strip(), restarted.stderr.strip())
        try:
            frames.next(time.monotonic() + 10)
            print("old connection after restart", "still open")
        except EOFError as error:
            print("old connection after restart", error)
        ready = False
        deadline = time.monotonic() + 15
        fresh = subprocess.Popen([BINARY, "connect"], env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        try:
            while not ready and time.monotonic() < deadline:
                try:
                    request(fresh.stdin.fileno(), 1, "events.subscribe", {})
                    after = read_line(fresh.stdout.fileno(), time.monotonic() + 2)["result"]
                    ready = True
                except (TimeoutError, EOFError, json.JSONDecodeError):
                    fresh.terminate()
                    fresh.wait(timeout=5)
                    fresh = subprocess.Popen([BINARY, "connect"], env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
            print("snapshot after restart", json.dumps(after))
            print("seq restarted with the process", after["seq"] < before, "before", before, "after", after["seq"])
            print("the restarted core still lists the terminal", [t["address"] for t in after["terminals"]])
        finally:
            fresh.terminate()
            fresh.wait(timeout=5)
    finally:
        for client in (plain, other, framed):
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
