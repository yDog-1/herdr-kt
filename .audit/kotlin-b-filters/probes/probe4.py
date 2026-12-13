# Reproduces the foreground-poll interference the review found, and the fix's effect.
# Mirrors namingDocumentsAsksForDocumentsAlone: docs-only subscriber, one live terminal,
# a label fact, then a document fact, and reads the delivered sequence against base+2.
from common import Session
import json, sys, time

def p(*a): print(*a, flush=True)

def attempt(fg_ms, drift):
    s = Session({"HC_FOREGROUND_MS": str(fg_ms)})
    try:
        ctl = s.connect()
        t = ctl.call("terminal.run", {"argv":["sleep","100"]})[0]["result"]["address"]
        sub = s.connect()
        base = sub.call("events.subscribe", {"docs":["app"]})[0]["result"]["seq"]
        time.sleep(drift)                      # a slow machine crossing the poll tick
        ctl.call("terminal.label", {"terminal": t, "labels":{"a":"1"}})
        ctl.call("doc.set", {"name":"app","value":{},"version":0})
        first = sub.read_line(timeout=10)
        params = first["params"]
        p("  HC_FOREGROUND_MS=%d drift=%.2fs base=%d delivered type=%s name=%s seq=%d want=%d %s"
          % (fg_ms, drift, base, params.get("type"),
             params.get("data",{}).get("name"), params["seq"], base+2,
             "PASS" if params["seq"]==base+2 else "FAIL"))
        return params["seq"] == base+2
    finally:
        p("  stop:", s.stop())
        s.close()

p("unpinned poll, slow body (the review's finding):")
unpinned = attempt(100, 0.15)
p("pinned poll, same drift (the fix):")
pinned = attempt(60000, 0.15)
p("RESULT: unpinned=%s pinned=%s" % (unpinned, pinned))
sys.exit(0 if (not unpinned and pinned) else 1)
