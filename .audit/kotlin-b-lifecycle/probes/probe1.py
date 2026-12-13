from common import Session
import json, os, signal, time, sys

s = Session({"HC_FOREGROUND_MS": "60000"})
try:
    ctl = s.connect()
    sub = s.connect()

    r, _ = ctl.call("terminal.run", {"argv": ["sleep", "100"], "keep": True, "name": "kept",
                                     "size": {"cols": 91, "rows": 29}})
    print("RUN kept:", json.dumps(r))
    t = r["result"]["address"]
    rec = r["result"]
    old_pid = rec["pid"]
    print("KEEP record:", json.dumps({k: rec.get(k) for k in ("address", "pid", "keep", "state", "cols", "rows", "name")}))
    print("SUBSCRIBE:", json.dumps(sub.call("events.subscribe", {"terminal": t})[0]))

    os.kill(old_pid, signal.SIGTERM)
    lost = sub.read_line()
    print("LOST:", json.dumps(lost))
    g, _ = ctl.call("terminal.get", {"terminal": t})
    print("AFTER LOST RECORD:", json.dumps(g["result"]))
    restarted = sub.read_line()
    print("RESTARTED:", json.dumps(restarted))
    g, _ = ctl.call("terminal.get", {"terminal": t})
    print("AFTER RESTART RECORD:", json.dumps(g["result"]))

    # a non-kept program killed by a signal stays finished, with no `lost`
    r, _ = ctl.call("terminal.run", {"argv": ["sleep", "100"]})
    t2 = r["result"]["address"]
    pid2 = r["result"]["pid"]
    print("RUN plain:", json.dumps(r))
    print("SUBSCRIBE2:", json.dumps(sub.call("events.subscribe", {"terminal": t2})[0]))
    os.kill(pid2, signal.SIGTERM)
    for i in range(4):
        try:
            e = sub.read_line(timeout=10)
        except TimeoutError:
            print("PLAIN event %d: TIMEOUT" % i)
            break
        print("PLAIN event %d:" % i, json.dumps(e))
        if e.get("params", {}).get("type") == "finished":
            break
    g, _ = ctl.call("terminal.get", {"terminal": t2})
    print("PLAIN RECORD:", json.dumps(g["result"]))
finally:
    print("STOP:", s.stop())
    s.close()
