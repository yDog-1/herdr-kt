import base64, json, os, shutil, subprocess, tempfile
BIN = "/tmp/herdr-core-official-0123.V2SilE/herdr-core"
root = tempfile.mkdtemp(prefix="hcf-probe5-")
env = {k: v for k, v in os.environ.items() if not k.startswith(("SSH_", "HC_"))}
for d in ("home", "run", "state", "config"): os.makedirs(os.path.join(root, d), exist_ok=True)
os.chmod(os.path.join(root, "run"), 0o700)
env.update({"HC_SESSION": "test-probe5", "HOME": root + "/home", "XDG_RUNTIME_DIR": root + "/run",
            "XDG_STATE_HOME": root + "/state", "XDG_CONFIG_HOME": root + "/config"})
p = subprocess.Popen([BIN, "connect"], cwd=root, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, bufsize=1)
n = [0]
def call(method, params):
    n[0] += 1
    p.stdin.write(json.dumps({"jsonrpc":"2.0","id":n[0],"method":method,"params":params}) + "\n"); p.stdin.flush()
    while True:
        line = p.stdout.readline()
        if not line: raise RuntimeError(p.stderr.read())
        m = json.loads(line)
        if m.get("id") == n[0]: return m
def b64(b): return base64.b64encode(b).decode()
def fresh(name, text):
    call("file.write", {"path":name,"cwd":root,"data":b64(text.encode())})
try:
    call("hello", {})
    fresh("pair.txt", "a")
    print("distinguish", call("file.edit", {"path":"pair.txt","cwd":root,"edits":[{"old":"a","new":"b"},{"old":"b","new":"c"}]}))
    print("on-disk", repr(open(root+"/pair.txt").read()))
    fresh("two.txt", "a b c\nd b e\n")
    print("two-edits", call("file.edit", {"path":"two.txt","cwd":root,"edits":[{"old":"a","new":"A"},{"old":"e\n","new":"E\n"}]}))
    print("on-disk2", repr(open(root+"/two.txt").read()))
finally:
    try: p.stdin.close()
    except Exception: pass
    p.wait(timeout=20)
    s = subprocess.run([BIN,"server","stop"], cwd=root, env=env, capture_output=True, text=True)
    print("server-stop", s.returncode, s.stdout.strip())
    shutil.rmtree(root, ignore_errors=True)
