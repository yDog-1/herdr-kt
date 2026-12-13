import json, os, subprocess, tempfile, time, shutil, select, threading

BIN = "/tmp/herdr-core-official-0123.V2SilE/herdr-core"

# Explicit pins for the wait/send surfaces: settle and started windows are the
# row's own values, quiet is zero so an agent send is not gated, foreground is
# pushed past the test unless the test needs it.
BASE_ENV = {
    "HC_SETTLE_MS": "0",
    "HC_QUIET_MS": "0",
    "HC_STARTED_MS": "1500",
    "HC_FOREGROUND_MS": "60000",
}


class Session:
    def __init__(self, extra_env=None):
        self.root = tempfile.mkdtemp(prefix="probe-wait-")
        for d in ("home", "run", "state", "config"):
            os.makedirs(os.path.join(self.root, d))
        os.chmod(os.path.join(self.root, "run"), 0o700)
        self.session = "test-probe-%d-%d" % (os.getpid(), int(time.time() * 1000) % 100000)
        env = {k: v for k, v in os.environ.items() if not k.startswith(("HC_", "SSH_"))}
        env.update(
            {
                "HC_SESSION": self.session,
                "HOME": os.path.join(self.root, "home"),
                "XDG_RUNTIME_DIR": os.path.join(self.root, "run"),
                "XDG_STATE_HOME": os.path.join(self.root, "state"),
                "XDG_CONFIG_HOME": os.path.join(self.root, "config"),
            }
        )
        env.update(BASE_ENV)
        if extra_env:
            env.update(extra_env)
        self.env = env
        self.procs = []
        self._stopped = False

    def connect(self):
        p = subprocess.Popen(
            ["/run/current-system/sw/bin/env", "--default-signal=HUP", BIN, "connect"],
            cwd=self.root,
            env=self.env,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=open(os.path.join(self.root, "stderr%d.log" % len(self.procs)), "w"),
            bufsize=0,
        )
        self.procs.append(p)
        return Conn(p)

    def touch(self, name):
        with open(os.path.join(self.root, name), "w"):
            pass

    def script(self, body):
        root = self.root
        return (
            "r(){ printf '\\033]7501;%s\\033\\\\' \"$1\"; }; "
            "w(){ while [ ! -e " + root + "/$1 ]; do sleep 0.02; done; }; " + body
        )

    def stop(self):
        if self._stopped:
            return "already-stopped"
        self._stopped = True
        for p in self.procs:
            try:
                p.stdin.close()
            except Exception:
                pass
            try:
                p.wait(10)
            except Exception:
                p.kill()
        out = subprocess.run(
            [BIN, "server", "stop"], cwd=self.root, env=self.env, capture_output=True, text=True
        )
        return out.stdout.strip()

    def close(self):
        shutil.rmtree(self.root, ignore_errors=True)


class Conn:
    _id = 0

    def __init__(self, p):
        self.p = p
        self.buf = b""

    def send(self, obj):
        self.p.stdin.write((json.dumps(obj) + "\n").encode())
        self.p.stdin.flush()

    def read_line(self, timeout=20):
        deadline = time.time() + timeout
        while b"\n" not in self.buf:
            r, _, _ = select.select([self.p.stdout], [], [], max(0, deadline - time.time()))
            if not r:
                raise TimeoutError("no line within %ss" % timeout)
            chunk = os.read(self.p.stdout.fileno(), 65536)
            if not chunk:
                raise EOFError("core closed")
            self.buf += chunk
        line, self.buf = self.buf.split(b"\n", 1)
        return json.loads(line.decode())

    def call(self, method, params=None, timeout=20):
        Conn._id += 1
        i = Conn._id
        self.send({"jsonrpc": "2.0", "id": i, "method": method, "params": params if params is not None else {}})
        notices = []
        while True:
            msg = self.read_line(timeout=timeout)
            if msg.get("id") == i:
                return msg, notices
            notices.append(msg)

    def call_bg(self, method, params=None, timeout=20):
        """Runs one call on this connection in a thread; join it to get the reply."""
        box = {}

        def run():
            started = time.time()
            try:
                box["reply"] = self.call(method, params, timeout=timeout)
            except Exception as e:  # noqa: BLE001
                box["error"] = repr(e)
            box["elapsed"] = round(time.time() - started, 3)

        t = threading.Thread(target=run)
        t.start()
        return t, box


def get(conn, t):
    r, _ = conn.call("terminal.get", {"terminal": t})
    if "result" not in r:
        raise AssertionError("terminal.get %s failed: %s" % (t, json.dumps(r)))
    return r["result"]


def wait_until(what, fn, timeout=20):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if fn():
            return
        time.sleep(0.02)
    raise AssertionError("timed out waiting for %s" % what)


def read_text(conn, t, lines=100):
    r, _ = conn.call("terminal.read", {"terminal": t, "lines": lines})
    return r["result"]["text"]


def status_state(conn, t):
    """The record's reported status word, or None while it never reported."""
    st = get(conn, t).get("status")
    return None if st is None else st["state"]
