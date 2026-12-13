"""Probe: wait on a flicker, on output, and on a stuck word (m5 rows 3, 4, 7)."""

from common import Session, get, wait_until, status_state, read_text
import json

s = Session()
try:
    c = s.connect()
    w = s.connect()  # background waits need their own connection

    # Row 4: a blocked word that flickers past on its way back to working.
    body = s.script("r state=working; w a; r state=blocked:kind=permission; r state=working; sleep 100")
    r, _ = c.call("terminal.run", {"argv": ["sh", "-c", body]})
    flick = r["result"]["address"]
    wait_until("working", lambda: status_state(c, flick) == "working")
    th, box = w.call_bg("terminal.wait", {"terminal": flick, "timeout": 10})
    s.touch("a")
    th.join(30)
    print("WAIT flicker:", json.dumps(box))

    # Row 7: output printed before the wait must not match; output after it does.
    body = s.script(
        "r state=working; echo READY-early; w b; r state=idle; w c; echo READY-now; w d; exit 4"
    )
    r, _ = c.call("terminal.run", {"argv": ["sh", "-c", body]})
    out = r["result"]["address"]
    wait_until("early output", lambda: "READY-early" in read_text(c, out))
    r, _ = c.call("terminal.wait", {"terminal": out, "output": "READY", "timeout": 0.75})
    print("WAIT output pre-printed timeout=0.75:", json.dumps(r["result"]))

    th, box = w.call_bg("terminal.wait", {"terminal": out, "output": "READY", "timeout": 10})
    s.touch("b")
    wait_until("idle", lambda: status_state(c, out) == "idle")
    s.touch("c")
    th.join(30)
    print("WAIT output after idle:", json.dumps(box))

    th, box = w.call_bg("terminal.wait", {"terminal": out, "output": "never printed", "timeout": 10})
    s.touch("d")
    th.join(30)
    print("WAIT output then exit:", json.dumps(box))

    r, _ = c.call("terminal.wait", {"terminal": out, "timeout": 5})
    print("WAIT finished:", json.dumps(r["result"]))

    # Row 3: an error word ends an output wait too.
    body = s.script("r state=working; w e; r state=error; sleep 100")
    r, _ = c.call("terminal.run", {"argv": ["sh", "-c", body]})
    err = r["result"]["address"]
    wait_until("working", lambda: status_state(c, err) == "working")
    th, box = w.call_bg("terminal.wait", {"terminal": err, "output": "never printed", "timeout": 10})
    s.touch("e")
    th.join(30)
    print("WAIT error on output wait:", json.dumps(box))
finally:
    print("STOP:", s.stop())
    s.close()
