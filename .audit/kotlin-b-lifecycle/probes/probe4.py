from common import Session
import json, os

s = Session({"HC_FOREGROUND_MS": "50"})
try:
    os.makedirs(s.path("sub"), exist_ok=True)
    ctl = s.connect()
    script = (
        "w(){ while [ ! -e %s/go ]; do sleep 0.02; done; }; w; cd %s/sub; exec sleep 100"
        % (s.root, s.root)
    )
    r, _ = ctl.call("terminal.run", {"argv": ["sh", "-c", script]})
    t = r["result"]["address"]
    print("RUN:", json.dumps({"address": t, "cwd": r["result"]["cwd"]}))
    sub = s.connect()
    print("SUB:", json.dumps(sub.call("events.subscribe", {"terminal": t})[0]))
    with open(s.path("go"), "w") as f:
        f.write("")
    while True:
        e = sub.read_line(timeout=30)
        p = e["params"]
        print("EVENT:", json.dumps({"type": p["type"], "seq": p.get("seq"),
                                    "data": p.get("data") if p["type"] != "foreground" or p["data"] and p["data"].get("name") == "sleep" else "<other fg>"}))
        if p["type"] == "foreground" and p["data"] and p["data"].get("name") == "sleep":
            event = p["data"]
            break
    g, _ = ctl.call("terminal.get", {"terminal": t})
    record = g["result"]["foreground"]
    print("EVENT DATA:", json.dumps(event))
    print("RECORD FG:", json.dumps(record))
    print("EQUAL:", json.dumps(record == event))
    print("CWD is sub:", os.path.realpath(event["cwd"]) == os.path.realpath(s.path("sub")))
finally:
    print("STOP:", s.stop())
    s.close()
