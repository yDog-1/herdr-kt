"""Probe: terminal.interrupt outcomes and terminal.keys encoding (m4 rows)."""

from common import Session, get, wait_until, status_state, read_text
import json, time

# A foreground poll fast enough for the shell-root gate; the rows do not set it.
s = Session({"HC_FOREGROUND_MS": "50"})
try:
    c = s.connect()
    w = s.connect()

    stops = s.script("stty raw -echo; r state=working; dd bs=1 count=1 >/dev/null 2>&1; r state=idle; sleep 100")
    stubborn = s.script("stty raw -echo; r state=working; sleep 100")
    quits = s.script("stty raw -echo; r state=working; dd bs=1 count=1 >/dev/null 2>&1; exit 0")
    ids = {}
    for name, body in (("stops", stops), ("stubborn", stubborn), ("quits", quits)):
        r, _ = c.call("terminal.run", {"argv": ["sh", "-c", body]})
        ids[name] = r["result"]["address"]
        wait_until(name, lambda t=ids[name]: status_state(c, t) == "working")
    for name in ("stops", "stubborn", "quits"):
        r, _ = c.call("terminal.interrupt", {"terminal": ids[name], "timeout": 1})
        print("INTERRUPT", name, ":", json.dumps(r["result"]))

    # No status reports: a shell that gets its terminal back has stopped its job.
    r, _ = c.call("terminal.run", {"argv": ["sh", "-i"]})
    shell = r["result"]["address"]
    r, _ = c.call("terminal.send", {"terminal": shell, "text": "sleep 100"})
    print("SEND to shell:", json.dumps(r["result"]))
    wait_until(
        "sleep in front",
        lambda: (get(c, shell).get("foreground") or {}).get("argv") == ["sleep", "100"],
    )
    r, _ = c.call("terminal.interrupt", {"terminal": shell, "timeout": 2})
    print("INTERRUPT shell:", json.dumps(r["result"]))

    deaf = s.script("trap '' INT; echo deaf; while :; do sleep 0.1; done")
    r, _ = c.call("terminal.run", {"argv": ["sh", "-c", deaf]})
    deafid = r["result"]["address"]
    wait_until("deaf", lambda: "deaf" in read_text(c, deafid))
    r, _ = c.call("terminal.interrupt", {"terminal": deafid, "timeout": 1})
    print("INTERRUPT deaf:", json.dumps(r["result"]))

    r, _ = c.call("terminal.send", {"terminal": ids["quits"], "text": "x"})
    print("SEND after exit:", json.dumps(r))

    # keys: encode for the program's current modes (DECCKM on => ESC O A for up).
    probe = (
        "stty raw -echo; printf '\\033[?1hready\\n'; "
        "while c=$(dd bs=1 count=1 2>/dev/null | od -An -tx1) && [ -n \"$c\" ]; do printf ' %s' $c; done"
    )
    r, _ = c.call("terminal.run", {"argv": ["sh", "-c", probe]})
    keyid = r["result"]["address"]
    wait_until("ready", lambda: "ready" in read_text(c, keyid))
    r, _ = c.call("terminal.keys", {"terminal": keyid, "keys": ["up", "ctrl+c", "a", "a", "a"]})
    print("KEYS:", json.dumps(r["result"]))
    wait_until("bytes", lambda: "1b 4f 41 03 61" in read_text(c, keyid))
    print("KEYS TEXT:", json.dumps(read_text(c, keyid)))
    r, _ = c.call("terminal.keys", {"terminal": keyid, "keys": ["hyper+q"]})
    print("KEYS invalid:", json.dumps(r))
finally:
    print("STOP:", s.stop())
    s.close()
