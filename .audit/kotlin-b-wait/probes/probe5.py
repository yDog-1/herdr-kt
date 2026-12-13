"""Probe: a live wait ends on the status change it was waiting for (m5 rows 1, 6)."""

from common import Session, get, wait_until, status_state
import json

s = Session()
try:
    c = s.connect()
    w = s.connect()

    body = s.script("r state=working; w a; r state=done:msg=b2s=; sleep 100")
    r, _ = c.call("terminal.run", {"argv": ["sh", "-c", body]})
    t = r["result"]["address"]
    wait_until("working", lambda: status_state(c, t) == "working")
    th, box = w.call_bg("terminal.wait", {"terminal": t, "timeout": 10})
    print("wait started while working; record now:", json.dumps({k: get(c, t)[k] for k in ("turn", "reported")}))
    s.touch("a")
    th.join(30)
    print("WAIT ends on status:", json.dumps(box))

    body = s.script("r state=working; w b; exit 4")
    r, _ = c.call("terminal.run", {"argv": ["sh", "-c", body]})
    t2 = r["result"]["address"]
    wait_until("working", lambda: status_state(c, t2) == "working")
    th, box = w.call_bg("terminal.wait", {"terminal": t2, "timeout": 10})
    s.touch("b")
    th.join(30)
    print("WAIT ends on exit:", json.dumps(box))

    # A wait on an unknown terminal is a not_found error, not an empty result.
    r, _ = c.call("terminal.wait", {"terminal": "t99", "timeout": 1})
    print("WAIT unknown:", json.dumps(r))
    # A negative timeout is refused before anything happens.
    r, _ = c.call("terminal.wait", {"terminal": t, "timeout": -1})
    print("WAIT negative:", json.dumps(r))
    r, _ = c.call("terminal.wait", {"timeout": 1})
    print("WAIT no target:", json.dumps(r))
finally:
    print("STOP:", s.stop())
    s.close()
