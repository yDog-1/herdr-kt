#!/usr/bin/env python3
"""Throwaway probe: observe pinned Core framed attach/channel behaviour."""
import json, os, shutil, struct, subprocess, sys, tempfile, time, select

BIN = "/tmp/herdr-core-official-0123.V2SilE/herdr-core"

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

def main():
    root = tempfile.mkdtemp(prefix="probe-04-", dir="/tmp")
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
        "HC_SESSION": "probe04-" + os.urandom(8).hex(),
    }
    for d in ("home", "run", "state", "config", "cache", "data"):
        os.makedirs(f"{root}/{d}", mode=0o700)
    print("session", env["HC_SESSION"], "root", root, file=sys.stderr)
    subprocess.run([BIN, "server", "start"], env=env, check=True, capture_output=True)
    try:
        p = subprocess.Popen([BIN, "connect"], env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        out = p.stdout
        # plain hello -> framed
        p.stdin.write(b'{"jsonrpc":"2.0","id":1,"method":"hello","params":{"framed":true}}\n')
        p.stdin.flush()
        line = out.readline()
        print("hello:", line.decode()[:200], file=sys.stderr)
        # create a terminal that prints something and stays alive
        run = {"jsonrpc":"2.0","id":2,"method":"terminal.run","params":{"argv":["sh","-c","printf 'hello-channel' ; read line"],"size":{"cols":80,"rows":24}}}
        p.stdin.write(frame(0, 0, json.dumps(run).encode()))
        p.stdin.flush()
        while True:
            ch, kind, payload = read_frame(out, 10)
            print(f"pre-attach frame ch={ch} kind={kind} len={len(payload)} {payload[:200]!r}", file=sys.stderr)
            if ch == 0 and kind == 0:
                msg = json.loads(payload)
                if msg.get("id") == 2:
                    terminal = msg["result"]["address"]; print("run result:", json.dumps(msg["result"])[:600], file=sys.stderr)
                    break
        # attach
        attach = {"jsonrpc":"2.0","id":3,"method":"terminal.attach","params":{"cols":80,"rows":24,"terminal":terminal}}
        p.stdin.write(frame(0, 0, json.dumps(attach).encode()))
        p.stdin.flush()
        channel = None
        for _ in range(20):
            ch, kind, payload = read_frame(out, 10)
            print(f"attach frame ch={ch} kind={kind} len={len(payload)} {payload[:300]!r}", file=sys.stderr)
            if ch == 0 and kind == 0:
                msg = json.loads(payload)
                if msg.get("id") == 3:
                    channel = msg["result"]["channel"]
                    print("attach result:", json.dumps(msg["result"])[:400], file=sys.stderr)
                    break
        # now read stream frames until quiet
        deadline = time.monotonic() + 3
        while time.monotonic() < deadline:
            try:
                ch, kind, payload = read_frame(out, 0.5)
            except TimeoutError:
                break
            print(f"stream frame ch={ch} kind={kind} len={len(payload)} {payload[:120]!r}", file=sys.stderr)
        # detach: CLOSE with empty payload
        p.stdin.write(frame(channel, 2, b""))
        p.stdin.flush()
        print("sent CLOSE on", channel, file=sys.stderr)
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline:
            try:
                ch, kind, payload = read_frame(out, 1)
            except TimeoutError:
                print("no frame after CLOSE", file=sys.stderr)
                break
            print(f"after-close frame ch={ch} kind={kind} len={len(payload)} {payload[:200]!r}", file=sys.stderr)
            if ch == channel and kind == 2:
                break
        # channel 0 still alive?
        get = {"jsonrpc":"2.0","id":4,"method":"terminal.get","params":{"terminal":terminal}}
        p.stdin.write(frame(0, 0, json.dumps(get).encode()))
        p.stdin.flush()
        ch, kind, payload = read_frame(out, 5)
        print(f"post-detach rpc ch={ch} kind={kind} {payload[:120]!r}", file=sys.stderr)
        p.stdin.close()
        p.wait(timeout=5)
    finally:
        subprocess.run([BIN, "server", "stop"], env=env, check=False, capture_output=True)
        shutil.rmtree(root, ignore_errors=True)

main()
