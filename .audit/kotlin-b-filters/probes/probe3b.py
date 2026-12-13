from common import Session
import json, sys
def p(*a): print(*a, flush=True)
s = Session()
try:
    ctl = s.connect()
    r,_ = ctl.call("terminal.run", {"argv":["sleep","100"]})
    tp = r["result"]["address"]; p("T", tp)
    late = s.connect()
    r,_ = late.call("events.subscribe", {"labels":{"late":"yes"}})
    p("SUB late:", json.dumps(r))
    r,_ = ctl.call("terminal.label", {"terminal": tp, "labels":{"late":"yes"}})
    p("LABEL:", json.dumps(r))
    p("EVENT:", json.dumps(late.read_line(timeout=5)))
    r,_ = ctl.call("terminal.run", {"argv":["sleep","100"], "labels":{"late":"yes"}})
    p("RUN2:", r["result"]["address"])
    p("CREATED:", json.dumps(late.read_line(timeout=5))[:800])
finally:
    p("STOP:", s.stop()); s.close()
