import base64, json, os, shutil, subprocess, tempfile

BIN = "/tmp/herdr-core-official-0123.V2SilE/herdr-core"
root = tempfile.mkdtemp(prefix="hcf-probe2-")
env = {k: v for k, v in os.environ.items() if not k.startswith(("SSH_", "HC_"))}
for d in ("home", "run", "state", "config"): os.makedirs(os.path.join(root, d), exist_ok=True)
os.chmod(os.path.join(root, "run"), 0o700)
env.update({"HC_SESSION": "test-probe2", "HOME": root + "/home", "XDG_RUNTIME_DIR": root + "/run",
            "XDG_STATE_HOME": root + "/state", "XDG_CONFIG_HOME": root + "/config"})
p = subprocess.Popen([BIN, "connect"], cwd=root, env=env, stdin=subprocess.PIPE,
                     stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, bufsize=1)
n = [0]
def call(method, params):
    n[0] += 1
    p.stdin.write(json.dumps({"jsonrpc":"2.0","id":n[0],"method":method,"params":params}) + "\n"); p.stdin.flush()
    while True:
        line = p.stdout.readline()
        if not line: raise RuntimeError(p.stderr.read())
        m = json.loads(line)
        if m.get("id") == n[0]: return m
def q(s): return json.dumps(s)
def b64(b): return base64.b64encode(b).decode()
try:
    call("hello", {})
    text = "a b c\nd b e\n"
    call("file.write", {"path":"t.txt","cwd":root,"data":b64(text.encode())})
    r = call("file.edit", {"path":"t.txt","cwd":root,"edits":[{"old":"a","new":"b"},{"old":"b c","new":"x"}]})
    print("edit-as-was", r)
    print("on-disk", repr(open(root+"/t.txt").read()))
    r = call("file.edit", {"path":"t.txt","cwd":root,"edits":[{"old":"a","new":"A"},{"old":" b ","new":"Z"}]})
    print("edit-ambiguous2", r)
    r = call("file.edit", {"path":"t.txt","cwd":root,"edits":[{"old":"a b","new":""},{"old":"b c","new":""}]})
    print("edit-overlap", r)
    r = call("file.edit", {"path":"t.txt","cwd":root,"edits":[{"old":"","new":"x"}]})
    print("edit-empty-old", r)
    r = call("file.edit", {"path":"t.txt","cwd":root,"edits":[{"old":"zzz","new":"x"}]})
    print("edit-missing", r)
    call("file.write", {"path":"empty.txt","cwd":root,"data":""})
    print("read-empty", call("file.read", {"path":"empty.txt","cwd":root}))
    call("file.write", {"path":"one.txt","cwd":root,"data":b64(b"1\n")})
    print("read-offset-3", call("file.read", {"path":"one.txt","cwd":root,"offset":3}))
    # multi-line >8MB, whole-line cap
    mk = call("terminal.run", {"argv":["sh","-c","yes 0123456789012345678901234567890123456789012345678901234567890123456789012345678901234567890123456789 | head -c 9000000 > many.txt"]})
    print("run-many", mk["result"]["state"])
    while True:
        g = call("terminal.get", {"terminal": mk["result"]["address"]})
        if g["result"]["state"] == "finished": break
    print("many-file-size", os.path.getsize(root + "/many.txt"))
    r = call("file.read", {"path":"many.txt","cwd":root})
    res = r["result"]; size = len(json.dumps(res))
    print("read-many", {"first":res["first"],"last":res["last"],"lines":res["lines"],"json_len":size,"ends_with_nl":res["text"].endswith("\n")})
    mk = call("terminal.run", {"argv":["sh","-c","head -c 9000000 /dev/zero | tr '\\0' 'a' > onebig.txt"]})
    while True:
        g = call("terminal.get", {"terminal": mk["result"]["address"]})
        if g["result"]["state"] == "finished": break
    print("onebig-size", os.path.getsize(root + "/onebig.txt"))
    print("read-onebig", call("file.read", {"path":"onebig.txt","cwd":root}))
finally:
    try: p.stdin.close()
    except Exception: pass
    p.wait(timeout=20)
    s = subprocess.run([BIN,"server","stop"], cwd=root, env=env, capture_output=True, text=True)
    print("server-stop", s.returncode, s.stdout.strip())
    shutil.rmtree(root, ignore_errors=True)
