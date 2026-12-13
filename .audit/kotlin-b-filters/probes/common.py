import json, os, subprocess, tempfile, time, shutil, sys, select

BIN = "/tmp/herdr-core-official-0123.V2SilE/herdr-core"

class Session:
    def __init__(self, extra_env=None):
        self.root = tempfile.mkdtemp(prefix="probe-filters-")
        for d in ("home","run","state","config"):
            os.makedirs(os.path.join(self.root,d))
        os.chmod(os.path.join(self.root,"run"), 0o700)
        self.session = "test-probe-%d-%d" % (os.getpid(), int(time.time()*1000)%100000)
        env = {k:v for k,v in os.environ.items() if not k.startswith(("HC_","SSH_"))}
        env.update({
            "HC_SESSION": self.session,
            "HOME": os.path.join(self.root,"home"),
            "XDG_RUNTIME_DIR": os.path.join(self.root,"run"),
            "XDG_STATE_HOME": os.path.join(self.root,"state"),
            "XDG_CONFIG_HOME": os.path.join(self.root,"config"),
        })
        if extra_env: env.update(extra_env)
        if extra_env: env.update(extra_env)
        self.env = env
        self.procs = []
    def connect(self):
        p = subprocess.Popen(["/run/current-system/sw/bin/env","--default-signal=HUP",BIN,"connect"],
                             cwd=self.root, env=self.env, stdin=subprocess.PIPE,
                             stdout=subprocess.PIPE, stderr=open(os.path.join(self.root,"stderr%d.log"%len(self.procs)),"w"), bufsize=0)
        self.procs.append(p)
        return Conn(p)
    def stop(self):
        for p in self.procs:
            try: p.stdin.close()
            except Exception: pass
            try: p.wait(10)
            except Exception: p.kill()
        out = subprocess.run([BIN,"server","stop"], cwd=self.root, env=self.env,
                             capture_output=True, text=True)
        return out.stdout.strip()
    def close(self):
        shutil.rmtree(self.root, ignore_errors=True)

class Conn:
    _id = 0
    def __init__(self, p):
        self.p = p
        self.buf = b""
    def send(self, obj):
        self.p.stdin.write((json.dumps(obj)+"\n").encode())
        self.p.stdin.flush()
    def read_line(self, timeout=20):
        deadline = time.time()+timeout
        while b"\n" not in self.buf:
            r,_,_ = select.select([self.p.stdout],[],[], max(0, deadline-time.time()))
            if not r: raise TimeoutError("no line within %ss" % timeout)
            chunk = os.read(self.p.stdout.fileno(), 65536)
            if not chunk: raise EOFError("core closed")
            self.buf += chunk
        line, self.buf = self.buf.split(b"\n",1)
        return json.loads(line.decode())
    def call(self, method, params=None):
        Conn._id += 1
        i = Conn._id
        self.send({"jsonrpc":"2.0","id":i,"method":method,"params":params if params is not None else {}})
        notices = []
        while True:
            msg = self.read_line()
            if msg.get("id") == i: return msg, notices
            notices.append(msg)
