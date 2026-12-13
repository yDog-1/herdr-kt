from common import Session
import json

s = Session({"HC_FOREGROUND_MS": "60000"})
try:
    ctl = s.connect()
    body = "w(){ while [ ! -e %s/go ]; do sleep 0.02; done; }; w; exit 3" % s.root
    r, _ = ctl.call("terminal.run", {"argv": ["sh", "-c", body], "keep": True})
    t = r["result"]["address"]
    sub = s.connect()
    print("SUB:", json.dumps(sub.call("events.subscribe", {"terminal": t})[0]))
    with open(s.path("go"), "w") as f:
        f.write("")
    print("EVENT:", json.dumps(sub.read_line(timeout=20)))
    g, _ = ctl.call("terminal.get", {"terminal": t})
    print("RECORD:", json.dumps({k: g["result"].get(k) for k in ("state", "reason", "exit_code", "signal", "keep", "finished_ms")}))
finally:
    print("STOP:", s.stop())
    s.close()
