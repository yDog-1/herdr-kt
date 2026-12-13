import base64, json, os, shutil, subprocess, sys, tempfile, time

BIN = "/tmp/herdr-core-official-0123.V2SilE/herdr-core"
root = tempfile.mkdtemp(prefix="hcf-probe-")
home = os.path.join(root, "home"); run = os.path.join(root, "run")
state = os.path.join(root, "state"); config = os.path.join(root, "config")
for d in (home, run, state, config): os.makedirs(d, exist_ok=True)
os.chmod(run, 0o700)
env = {k: v for k, v in os.environ.items() if not k.startswith(("SSH_", "HC_"))}
env.update({"HC_SESSION": "test-probe-files", "HOME": home, "XDG_RUNTIME_DIR": run,
            "XDG_STATE_HOME": state, "XDG_CONFIG_HOME": config})
p = subprocess.Popen([BIN, "connect"], cwd=root, env=env, stdin=subprocess.PIPE,
                     stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, bufsize=1)
nextid = [0]
def call(method, params):
    nextid[0] += 1
    i = nextid[0]
    p.stdin.write(json.dumps({"jsonrpc":"2.0","id":i,"method":method,"params":params}) + "\n")
    p.stdin.flush()
    while True:
        line = p.stdout.readline()
        if not line: raise RuntimeError("closed: " + p.stderr.read())
        msg = json.loads(line)
        if msg.get("id") == i: return msg

def show(label, v):
    s = json.dumps(v)
    print(label, s[:600])

def b64(b): return base64.b64encode(b).decode()

source = "".join(f"fn f{i}() -> u32 {{\n    {i}\n}}\n" for i in range(1, 6001))
here = root
try:
    show("hello", call("hello", {}))
    w = call("file.write", {"path": "src/lib.rs", "cwd": here, "data": b64(source.encode())})
    show("write", w)
    r = call("file.read", {"path": "src/lib.rs", "cwd": here})
    show("read-all", {"first": r["result"]["first"], "last": r["result"]["last"], "lines": r["result"]["lines"], "len": len(r["result"]["text"]), "head": r["result"]["text"][:40]})
    part = call("file.read", {"path": "src/lib.rs", "cwd": here, "offset": 4, "limit": 3})
    show("read-part", part)
    e = call("file.edit", {"path": "src/lib.rs", "cwd": here, "edits": [{"old": "fn f5000() -> u32 {", "new": "fn added() -> u32 {\n    0\n}\n\nfn f5000() -> u32 {"}, {"old": "    7\n", "new": "    70\n"}]})
    show("edit-ok", e)
    e2 = call("file.edit", {"path": "src/lib.rs", "cwd": here, "edits": [{"old": "fn f1(", "new": "fn g1("}, {"old": "u32", "new": "u64"}]})
    show("edit-ambiguous", e2)
    show("read-missing", call("file.read", {"path": "nope", "cwd": here}))
    d = os.path.join(root, "w"); os.makedirs(d, exist_ok=True)
    open(os.path.join(d, "run.sh"), "w").write("old")
    os.chmod(os.path.join(d, "run.sh"), 0o750)
    os.symlink("run.sh", os.path.join(d, "link"))
    show("write-link", call("file.write", {"path": "link", "cwd": d, "data": b64(b"#!/bin/sh\n")}))
    st = os.lstat(os.path.join(d, "link")); target = os.stat(os.path.join(d, "run.sh"))
    print("link-islink", os.path.islink(os.path.join(d, "link")), "mode", oct(target.st_mode & 0o777), "names", sorted(os.listdir(d)))
    print("target-content", repr(open(os.path.join(d, "run.sh")).read()))
    os.symlink("later.sh", os.path.join(d, "dangling"))
    show("write-dangling", call("file.write", {"path": "dangling", "cwd": d, "data": b64(b"x")}))
    print("dangling", repr(open(os.path.join(d, "later.sh")).read()), os.path.islink(os.path.join(d, "dangling")))
    # relative cwd resolves against the core's cwd
    show("read-relcwd", call("file.read", {"path": "src/lib.rs", "cwd": "src"}))
    show("read-abs", call("file.read", {"path": os.path.join(root, "src/lib.rs")}))
    open(os.path.join(d, "bin"), "wb").write(b"\xff\xfe")
    show("read-not-text", call("file.read", {"path": "bin", "cwd": d}))
    os.mkfifo(os.path.join(d, "fifo"))
    show("read-fifo", call("file.read", {"path": "fifo", "cwd": d}))
    with open(os.path.join(d, "huge"), "wb") as f: f.truncate(65 << 20)
    show("read-huge", call("file.read", {"path": "huge", "cwd": d}))
    show("write-over-8mb", call("file.write", {"path": "big", "cwd": d, "data": b64(b"x" * ((8 << 20) + 1))}))
    show("edit-empty", call("file.edit", {"path": "src/lib.rs", "cwd": here, "edits": []}))
    show("read-offset-0", call("file.read", {"path": "src/lib.rs", "cwd": here, "offset": 0}))
    show("read-offset-past", call("file.read", {"path": "src/lib.rs", "cwd": here, "offset": 18001}))
finally:
    try: p.stdin.close()
    except Exception: pass
    p.wait(timeout=20)
    stop = subprocess.run([BIN, "server", "stop"], cwd=root, env=env, capture_output=True, text=True)
    print("server-stop", stop.returncode, stop.stdout.strip())
    shutil.rmtree(root, ignore_errors=True)
