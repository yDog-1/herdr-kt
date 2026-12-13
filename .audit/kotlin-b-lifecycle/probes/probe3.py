from common import Session
import json, struct

s = Session({"HC_FOREGROUND_MS": "60000"})
try:
    ctl = s.connect()
    sub = s.connect()
    r, _ = ctl.call("terminal.run", {"argv": ["sleep", "100"], "size": {"cols": 80, "rows": 24}})
    t = r["result"]["address"]
    print("RUN:", json.dumps({"address": t, "cols": r["result"]["cols"], "rows": r["result"]["rows"]}))
    print("SUB:", json.dumps(sub.call("events.subscribe", {"terminal": t})[0]))

    viewer = s.connect(framed=True)
    attach = viewer.call_framed("terminal.attach", {"terminal": t, "cols": 100, "rows": 30})
    res = attach["result"]
    print("ATTACH:", json.dumps({k: res.get(k) for k in ("channel", "automatic_input", "resize_notifications")}),
          "cols/rows:", res["terminal"]["cols"], res["terminal"]["rows"])
    print("SIZE EVENT after attach:", json.dumps(sub.read_line(timeout=15)))

    ch = res["channel"]
    viewer.wf(ch, 3, struct.pack("<hh", 90, 20))
    print("SIZE EVENT after RESIZE:", json.dumps(sub.read_line(timeout=15)))
    g, _ = ctl.call("terminal.get", {"terminal": t})
    print("RECORD:", json.dumps({"cols": g["result"]["cols"], "rows": g["result"]["rows"]}))

    # the same resize through terminal.resize? not in the schema; skip
finally:
    print("STOP:", s.stop())
    s.close()
