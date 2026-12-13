"""Probe: send turns and the wait that follows them (m5 rows 8, 9, 10)."""

from common import Session, get, wait_until, status_state
import json, time

s = Session()
try:
    c = s.connect()
    w = s.connect()  # background waits only

    # The caller identity: a live terminal that never reports, as an agent is.
    r, _ = c.call("terminal.run", {"argv": ["sleep", "100"]})
    caller = r["result"]["address"]
    print("CALLER:", caller)

    # Row 8: a turn that already ended before the bare wait starts.
    body = s.script("stty -echo; r state=idle; while read -r l; do r state=working; r state=done; done")
    r, _ = c.call("terminal.run", {"argv": ["sh", "-c", body]})
    t = r["result"]["address"]
    wait_until("idle", lambda: status_state(c, t) == "idle")
    r, _ = c.call("terminal.send", {"terminal": t, "text": "go", "caller": caller})
    print("SEND:", json.dumps(r["result"]))
    wait_until("turn 1", lambda: get(c, t)["turn"] == 1)
    started = time.time()
    r, _ = c.call("terminal.wait", {"terminal": t, "caller": caller, "timeout": 5})
    print("WAIT after ended turn (%.3fs):" % (time.time() - started), json.dumps(r["result"]))
    started = time.time()
    r, _ = c.call("terminal.wait", {"terminal": t, "caller": caller, "timeout": 5})
    print("WAIT again (%.3fs):" % (time.time() - started), json.dumps(r["result"]))

    # send with wait on a turn that has already ended: expect status done, turn 2.
    r, _ = c.call("terminal.send", {"terminal": t, "text": "again", "caller": caller, "wait": True, "timeout": 10})
    print("SEND wait:", json.dumps(r["result"]))

    # Row 10: a send that did not start work is never reported finished.
    body = s.script("stty -echo; r state=idle; read -r l; w go; r state=working; r state=done; sleep 100")
    r, _ = c.call("terminal.run", {"argv": ["sh", "-c", body]})
    lazy = r["result"]["address"]
    wait_until("idle", lambda: status_state(c, lazy) == "idle")
    started = time.time()
    r, _ = c.call("terminal.send", {"terminal": lazy, "text": "task", "caller": caller, "wait": True, "timeout": 10})
    print("SEND wait not started (%.3fs):" % (time.time() - started), json.dumps(r["result"]))
    th, box = w.call_bg("terminal.wait", {"terminal": lazy, "caller": caller, "timeout": 10})
    s.touch("go")
    th.join(30)
    print("WAIT plain after not_started:", json.dumps(box))

    # Row 9: a retry after a timeout still waits for the sent turn.
    body = s.script(
        "stty -echo; r state=idle; read -r l; r state=working; w a; r state=done; r state=working; sleep 100"
    )
    r, _ = c.call("terminal.run", {"argv": ["sh", "-c", body]})
    retry = r["result"]["address"]
    wait_until("idle", lambda: status_state(c, retry) == "idle")
    r, _ = c.call("terminal.send", {"terminal": retry, "text": "task", "caller": caller})
    print("SEND retry:", json.dumps(r["result"]))
    r, _ = c.call("terminal.wait", {"terminal": retry, "caller": caller, "timeout": 0.05})
    print("WAIT during sent turn timeout=0.05:", json.dumps(r["result"]))
    s.touch("a")
    wait_until(
        "next turn",
        lambda: get(c, retry)["turn"] == 1 and status_state(c, retry) == "working",
    )
    started = time.time()
    r, _ = c.call("terminal.wait", {"terminal": retry, "caller": caller, "timeout": 5})
    print("WAIT retry (%.3fs):" % (time.time() - started), json.dumps(r["result"]))

    # The silent program's send: started is null, and the plain wait follows no turn.
    r, _ = c.call("terminal.run", {"argv": ["cat"]})
    silent = r["result"]["address"]
    started = time.time()
    r, _ = c.call("terminal.send", {"terminal": silent, "text": "x", "caller": caller})
    print("SEND silent (%.3fs):" % (time.time() - started), json.dumps(r["result"]))
finally:
    print("STOP:", s.stop())
    s.close()
