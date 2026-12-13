import json, os, shutil, subprocess, sys, tempfile, time, signal

BIN = "/tmp/herdr-core-official-0123.V2SilE/herdr-core"
root = tempfile.mkdtemp(prefix="probe-stop-")
for d in ("home","run","state","config"): os.makedirs(os.path.join(root,d))
os.chmod(os.path.join(root,"run"), 0o700)
env = dict(os.environ)
for k in ("HC_TERMINAL_ID","HC_SOCKET","SSH_CONNECTION","SSH_CLIENT","SSH_TTY"): env.pop(k, None)
env.update(HC_SESSION="probe-"+str(os.getpid()), HOME=root+"/home",
           XDG_RUNTIME_DIR=root+"/run", XDG_STATE_HOME=root+"/state", XDG_CONFIG_HOME=root+"/config")

class Conn:
    def __init__(self, env_sig=signal.SIGHUP):
        self.p = subprocess.Popen(["env","--default-signal=HUP",BIN,"connect"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, cwd=root, env=env, bufsize=0)
    def call(self, i, method, params=None):
        req = {"jsonrpc":"2.0","id":i,"method":method,"params":params or {}}
        self.p.stdin.write((json.dumps(req)+"\n").encode()); self.p.stdin.flush()
        while True:
            line = self.p.stdout.readline()
            if not line: raise RuntimeError("closed: "+self.p.stderr.read().decode()[:300])
            msg = json.loads(line)
            if msg.get("id") == i: return msg

c = Conn()
print("hello", c.call(1,"hello")["result"]["version"])
r = c.call(2,"terminal.run",{"argv":["sh","-c","echo bye"]})
print("run1", r["result"]["address"], r["result"]["state"])
t1 = r["result"]["address"]
deadline=time.time()+10
while True:
    rec = c.call(3,"terminal.get",{"terminal":t1})["result"]
    if rec["state"]=="finished": break
    if time.time()>deadline: raise SystemExit("t1 never finished")
    time.sleep(0.05)
print("t1 finished exit", rec["exit_code"], rec["reason"])
r = c.call(4,"terminal.run",{"argv":["sleep","100"]})
t2 = r["result"]["address"]; pid = r["result"]["pid"]
print("run2", t2, "pid", pid)

stop = subprocess.run([BIN,"server","stop"], env=env, cwd=root, capture_output=True, text=True)
print("stop", stop.returncode, stop.stdout.strip()[:200])

def alive(pid):
    try: os.kill(pid,0); return True
    except OSError: return False
time.sleep(0.3)
print("pid2 alive after stop?", alive(pid))

c2 = Conn()
print("hello after stop", c2.call(1,"hello")["result"]["version"])
rd = c2.call(2,"terminal.read",{"terminal":t1,"lines":100})
print("read t1 text", repr(rd.get("result",{}).get("text"))[:80])
g = c2.call(3,"terminal.get",{"terminal":t2})
print("get t2", json.dumps(g.get("result") or g.get("error"))[:400])
r3 = c2.call(4,"terminal.run",{"argv":["true"]})
print("run3 address", r3.get("result",{}).get("address"))
stop2 = subprocess.run([BIN,"server","stop"], env=env, cwd=root, capture_output=True, text=True)
print("stop2", stop2.returncode, stop2.stdout.strip()[:200])
stop3 = subprocess.run([BIN,"server","stop"], env=env, cwd=root, capture_output=True, text=True)
print("stop3", stop3.returncode, stop3.stdout.strip()[:200])
shutil.rmtree(root, ignore_errors=True)
