from common import Session
import json, os, signal, time

s = Session({"HC_FOREGROUND_MS": "60000"})
try:
    ctl = s.connect()
    r, _ = ctl.call("terminal.run", {"argv": ["sleep", "100"]})
    t = r["result"]["address"]

    sub = s.connect()
    print("SUB1:", json.dumps(sub.call("events.subscribe", {"terminal": t})[0]))

    keep_on, _ = ctl.call("terminal.keep", {"terminal": t, "keep": True})
    print("KEEP ON reply:", json.dumps(keep_on))
    print("KEEP ON event:", json.dumps(sub.read_line()))
    g, _ = ctl.call("terminal.get", {"terminal": t})
    print("KEEP ON record keep:", json.dumps(g["result"]["keep"]))

    keep_off, _ = ctl.call("terminal.keep", {"terminal": t, "keep": False})
    print("KEEP OFF reply:", json.dumps(keep_off))
    print("KEEP OFF event:", json.dumps(sub.read_line()))
    g, _ = ctl.call("terminal.get", {"terminal": t})
    print("KEEP OFF record keep:", json.dumps(g["result"]["keep"]))

    # a non-kept program killed by a signal stays finished, with no `lost` event
    r, _ = ctl.call("terminal.run", {"argv": ["sleep", "100"]})
    t2 = r["result"]["address"]
    pid2 = r["result"]["pid"]
    sub2 = s.connect()
    print("SUB2:", json.dumps(sub2.call("events.subscribe", {"terminal": t2})[0]))
    os.kill(pid2, signal.SIGTERM)
    events = []
    while True:
        e = sub2.read_line(timeout=15)
        events.append(e)
        print("PLAIN event:", json.dumps(e))
        if e.get("params", {}).get("type") in ("finished", "lost"):
            break
    g, _ = ctl.call("terminal.get", {"terminal": t2})
    print("PLAIN RECORD:", json.dumps(g["result"]))
finally:
    print("STOP:", s.stop())
    s.close()
