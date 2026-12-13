from common import Session, Conn
import json, time, sys

s = Session()
try:
    ctl = s.connect()
    sub = s.connect()
    reply, notices = sub.call("events.subscribe", {"docs":["app","job.*"]})
    print("SUBSCRIBE docs:", json.dumps(reply))
    assert notices == []

    # docs only => empty terminal snapshot even though a terminal will exist
    r,_ = ctl.call("terminal.run", {"argv":["sleep","100"]})
    print("RUN:", json.dumps(r))
    t = r["result"]["address"]

    r,_ = ctl.call("doc.set", {"name":"app2","value":{},"version":0})
    print("SET app2:", json.dumps(r))
    r,_ = ctl.call("doc.set", {"name":"app","value":{"k":1},"version":0})
    print("SET app:", json.dumps(r))

    e1 = sub.read_line()
    print("EVENT1:", json.dumps(e1))
    r,_ = ctl.call("doc.get", {"name":"app"})
    print("GET app:", json.dumps(r))
    # now a matching terminal is live; a fresh docs-only subscribe must still be empty
    sub2 = s.connect()
    reply2,_ = sub2.call("events.subscribe", {"docs":["job.*"]})
    print("SUBSCRIBE2:", json.dumps(reply2))

    # prefix behavior
    ctl.call("doc.set", {"name":"jobs","value":{},"version":0})
    ctl.call("doc.set", {"name":"job.7","value":{},"version":0})
    ctl.call("doc.set", {"name":"job.","value":{},"version":0})
    print("EVENT2:", json.dumps(sub2.read_line()))
    print("EVENT3:", json.dumps(sub2.read_line()))
    print("NEXT-3(should block, use 1s):")
finally:
    print("STOP:", s.stop())
    s.close()
