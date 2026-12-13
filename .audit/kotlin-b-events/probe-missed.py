import json, os, shutil, subprocess, tempfile, time

BIN = "/tmp/herdr-core-official-0123.V2SilE/herdr-core"
root = tempfile.mkdtemp(prefix="probe-miss-")
for d in ("home","run","state","config"): os.makedirs(os.path.join(root,d))
os.chmod(os.path.join(root,"run"), 0o700)
env = dict(os.environ)
for k in ("HC_TERMINAL_ID","HC_SOCKET","SSH_CONNECTION","SSH_CLIENT","SSH_TTY"): env.pop(k, None)
env.update(HC_SESSION="probe-"+str(os.getpid()), HOME=root+"/home", HC_HEARTBEAT_MS="100",
           XDG_RUNTIME_DIR=root+"/run", XDG_STATE_HOME=root+"/state", XDG_CONFIG_HOME=root+"/config")

class Conn:
    def __init__(self):
        self.p = subprocess.Popen(["env","--default-signal=HUP",BIN,"connect"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, cwd=root, env=env, bufsize=0)
    def call(self, i, method, params=None):
        req = {"jsonrpc":"2.0","id":i,"method":method,"params":params or {}}
        self.p.stdin.write((json.dumps(req)+"\n").encode()); self.p.stdin.flush()
        while True:
            line = self.p.stdout.readline()
            if not line: raise RuntimeError("closed: "+self.p.stderr.read().decode()[:300])
            msg = json.loads(line)
            if msg.get("id") == i: return msg

slow = Conn()
sub = slow.call(1,"events.subscribe")
print("snapshot keys", sorted(sub["result"].keys()), "seq", sub["result"]["seq"], "channel", sub["result"]["channel"])
control = Conn()
flood = "r(){ printf '\\033]7501;%s\\033\\\\' \"$1\"; }; i=0; while [ $i -lt 3000 ]; do r state=working:progress=0; r state=working:progress=1; i=$((i+1)); done; r state=done; sleep 100"
r = control.call(1,"terminal.run",{"argv":["sh","-c",flood]})
t = r["result"]["address"]
print("flood terminal", t)
start=time.time(); done=None
while time.time()-start < 90:
    rec = control.call(2,"terminal.get",{"terminal":t})["result"]
    if rec["status"] and rec["status"].get("state")=="done": done=rec; break
    time.sleep(0.05)
print("reached done in %.2fs" % (time.time()-start), "status", done and done["status"])
mark=time.time()
events=0; missed=None; missed_terminals=None; done_event=None; beat=None
while time.time()-mark < 30:
    line = slow.p.stdout.readline()
    if not line: print("subscriber closed"); break
    msg = json.loads(line)
    m = msg.get("method")
    if m == "event":
        events += 1
        p = msg["params"]
        if p.get("terminal")==t and p.get("data",{}).get("status",{}) and p["data"]["status"].get("state")=="done": done_event=done_event or p
    elif m == "missed":
        missed = missed or msg["params"]
        hits = [x for x in msg["params"]["terminals"] if x.get("address")==t]
        if hits: missed_terminals = hits[0]
        if done_event or (missed_terminals and (missed_terminals.get("status") or {}).get("state")=="done"):
            pass
    elif m == "heartbeat":
        beat = msg["params"]
        if missed and (done_event or missed_terminals): break
print("events read before stop", events)
print("missed params keys", missed and sorted(missed.keys()), "seq", missed and missed["seq"])
print("missed snapshot terminal state", missed_terminals and (missed_terminals.get("status") or {}).get("state"))
print("done event seq", done_event and done_event["seq"], "heartbeat seq", beat and beat["seq"])
subprocess.run([BIN,"server","stop"], env=env, cwd=root, capture_output=True)
shutil.rmtree(root, ignore_errors=True)
