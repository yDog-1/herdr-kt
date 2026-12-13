from common import Session
import json, os, signal, time

s = Session({"HC_FOREGROUND_MS": "60000"})
try:
    os.makedirs(s.path("config/herdr-core"), exist_ok=True)
    with open(s.path("config/herdr-core/config.toml"), "w") as f:
        f.write("shell = []\n")

    ctl = s.connect()
    r, _ = ctl.call("terminal.run", {"argv": ["sleep", "100"], "keep": True})
    t = r["result"]["address"]
    print("RUN:", json.dumps({"address": t, "pid": r["result"]["pid"], "keep": r["result"]["keep"]}))

    st, _ = ctl.call("server.status", {})
    print("STATUS:", json.dumps(st["result"]))

    sub = s.connect()
    print("SUB:", json.dumps(sub.call("events.subscribe", {"terminal": t})[0]))

    holder = st["result"]["holder"]["pid"]
    os.kill(holder, signal.SIGKILL)
    lost = sub.read_line(timeout=30)
    print("LOST:", json.dumps(lost))
    g, _ = ctl.call("terminal.get", {"terminal": t})
    print("LOST RECORD:", json.dumps({k: g["result"].get(k) for k in ("state", "reason", "pid", "keep", "signal", "exit_code", "finished_ms")}))

    reply, _ = ctl.call("terminal.keep", {"terminal": t, "keep": False})
    print("KEEP OFF reply:", json.dumps(reply))
    e1 = sub.read_line(timeout=15)
    print("EVENT1:", json.dumps(e1))
    e2 = sub.read_line(timeout=15)
    print("EVENT2:", json.dumps(e2))
    g, _ = ctl.call("terminal.get", {"terminal": t})
    print("FINAL RECORD:", json.dumps({k: g["result"].get(k) for k in ("state", "reason", "pid", "keep", "signal", "exit_code", "finished_ms")}))
finally:
    print("STOP:", s.stop())
    s.close()
