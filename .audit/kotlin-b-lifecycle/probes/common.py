import json, os, subprocess, tempfile, time, shutil, select, struct, sys

BIN = "/tmp/herdr-core-official-0123.V2SilE/herdr-core"

class Session:
    def __init__(self, extra_env=None):
        self.root = tempfile.mkdtemp(prefix="probe-life-")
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
        self.env = env
        self.procs = []
    def path(self, *parts):
        return os.path.join(self.root, *parts)
    def connect(self, framed=False):
        p = subprocess.Popen(["/run/current-system/sw/bin/env","--default-signal=HUP",BIN,"connect"],
                             cwd=self.root, env=self.env, stdin=subprocess.PIPE,
                             stdout=subprocess.PIPE, stderr=open(self.path("stderr%d.log"%len(self.procs)),"w"), bufsize=0)
        self.procs.append(p)
        conn = Conn(p)
        if framed:
            conn.send({"jsonrpc":"2.0","id":0,"method":"hello","params":{"framed":True}})
            conn.read_line()
            conn.framed = True
        return conn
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
        self.framed = False
    def wf(self, ch, kind, payload):
        self.p.stdin.write(struct.pack("<IBI", ch, kind, len(payload)) + payload)
        self.p.stdin.flush()
    def rf(self, timeout=20):
        deadline = time.time()+timeout
        def rd(n):
            got = b""
            while len(got) < n:
                r,_,_ = select.select([self.p.stdout],[],[], max(0, deadline-time.time()))
                if not r: raise TimeoutError("no %d bytes (got %d)" % (n, len(got)))
                c = os.read(self.p.stdout.fileno(), n-len(got))
                if not c: raise EOFError("core closed")
                got += c
            return got
        h = rd(9)
        ch, kind, ln = struct.unpack("<IBI", h)
        return ch, kind, (rd(ln) if ln else b"")
    def send(self, obj):
        assert not self.framed, "plain send after framed hello"
        self.p.stdin.write((json.dumps(obj)+"\n").encode())
        self.p.stdin.flush()
    def read_line(self, timeout=20):
        if self.framed:
            raise RuntimeError("line read on a framed connection")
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
    def call_framed(self, method, params=None, id=None):
        if id is None:
            Conn._id += 1
            id = Conn._id
        self.wf(0, 0, json.dumps({"jsonrpc":"2.0","id":id,"method":method,"params":params if params is not None else {}}).encode())
        while True:
            ch, kind, pl = self.rf()
            if ch == 0 and kind == 0:
                msg = json.loads(pl)
                if msg.get("id") == id: return msg
