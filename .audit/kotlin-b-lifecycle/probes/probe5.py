from common import Session
import json

s = Session({"HC_FOREGROUND_MS": "60000"})
try:
    ctl = s.connect()
    sub = s.connect()
    print("SUB:", json.dumps(sub.call("events.subscribe", {})[0]))
    prog = "for i in 1 2 3 4 5 6 7 8 9; do printf '\\033]2;spin %s\\007' $i; done; sleep 100"
    r, _ = ctl.call("terminal.run", {"argv": ["sh", "-c", prog]})
    t = r["result"]["address"]
    print("RUN:", json.dumps({"address": t, "title": r["result"]["title"]}))
    titles = []
    while True:
        e = sub.read_line(timeout=20)
        p = e.get("params") or {}
        if p.get("type") == "title":
            titles.append(p["data"]["title"])
            print("TITLE EVENT:", json.dumps(e))
            if p["data"]["title"] == "spin 9":
                break
    print("TITLES:", json.dumps(titles))
    g, _ = ctl.call("terminal.get", {"terminal": t})
    print("RECORD TITLE:", json.dumps(g["result"]["title"]))
finally:
    print("STOP:", s.stop())
    s.close()
