"""Probe: wait status semantics (m5 rows 1, 2, 5, 6)."""

from common import Session, get, wait_until, status_state
import json, time

s = Session()
try:
    c = s.connect()

    # t1: reports working, waits for `a`, then done, then sleeps.
    body = s.script("r state=working; w a; r state=done:msg=b2s=; sleep 100")
    r, _ = c.call("terminal.run", {"argv": ["sh", "-c", body]})
    t1 = r["result"]["address"]
    print("RUN t1:", json.dumps(r["result"]))
    wait_until("working", lambda: status_state(c, t1) == "working")

    started = time.time()
    r, _ = c.call("terminal.wait", {"terminal": t1, "timeout": 0.5})
    print("WAIT working timeout=0.5 (%.3fs):" % (time.time() - started), json.dumps(r["result"]))

    s.touch("a")
    wait_until("turn 1", lambda: get(c, t1)["turn"] == 1)
    started = time.time()
    r, _ = c.call("terminal.wait", {"terminal": t1, "timeout": 5})
    print("WAIT already done (%.3fs):" % (time.time() - started), json.dumps(r["result"]))

    # t2: never reports status; waits for `c`, then exits 4.
    body = s.script("w c; exit 4")
    r, _ = c.call("terminal.run", {"argv": ["sh", "-c", body]})
    t2 = r["result"]["address"]
    print("RUN t2:", json.dumps(r["result"]))
    r, _ = c.call("terminal.get", {"terminal": t2})
    print("GET t2 before:", json.dumps(r["result"]))

    started = time.time()
    r, _ = c.call("terminal.wait", {"terminal": t2, "timeout": 0.5})
    print("WAIT silent timeout=0.5 (%.3fs):" % (time.time() - started), json.dumps(r["result"]))

    s.touch("c")
    wait_until("finished", lambda: get(c, t2).get("state") == "finished")
    started = time.time()
    r, _ = c.call("terminal.wait", {"terminal": t2, "timeout": 5})
    print("WAIT after exit (%.3fs):" % (time.time() - started), json.dumps(r["result"]))

    # A reporting program that exits on release.
    body = s.script("r state=working; w d; exit 4")
    r, _ = c.call("terminal.run", {"argv": ["sh", "-c", body]})
    t3 = r["result"]["address"]
    wait_until("working", lambda: status_state(c, t3) == "working")
    th, box = c.call_bg("terminal.wait", {"terminal": t3, "timeout": 10})
    s.touch("d")
    th.join(30)
    print("WAIT bg until exit:", json.dumps(box))
finally:
    print("STOP:", s.stop())
    s.close()
