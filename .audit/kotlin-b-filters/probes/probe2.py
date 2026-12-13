from common import Session
import json

s = Session()
try:
    ctl = s.connect()
    a, _ = ctl.call("terminal.run", {"argv":["sleep","100"], "labels":{"team":"red","role":"web"}})
    b, _ = ctl.call("terminal.run", {"argv":["sleep","100"]})
    ta, tb = a["result"]["address"], b["result"]["address"]
    print("A/B:", ta, tb, a["result"]["labels"], a["result"]["parent"], b["result"]["parent"])

    # terminal filter suppresses docs
    sub = s.connect()
    reply, _ = sub.call("events.subscribe", {"terminal": ta})
    print("SUB addr:", json.dumps(reply))
    ctl.call("doc.set", {"name":"anything","value":{},"version":0})
    ctl.call("terminal.label", {"terminal": ta, "labels":{"x":"y"}})
    print("FIRST (expect labels):", json.dumps(sub.read_line()))

    # docs + terminal hears both
    both = s.connect()
    r,_ = both.call("events.subscribe", {"terminal": ta, "docs":["app"]})
    print("SUB both:", json.dumps(r))
    ctl.call("doc.set", {"name":"app","value":{},"version":0})
    ctl.call("terminal.label", {"terminal": ta, "labels":{"x":"z"}})
    print("BOTH1 (doc):", json.dumps(both.read_line()))
    print("BOTH2 (labels):", json.dumps(both.read_line()))

    # label filter snapshot + delivery
    lab = s.connect()
    r,_ = lab.call("events.subscribe", {"labels":{"team":"red"}})
    print("SUB label:", json.dumps(r))
    lab2 = s.connect()
    r,_ = lab2.call("events.subscribe", {"labels":{"team":"red","role":"web"}})
    print("SUB label2:", json.dumps(r)["terminals"] if False else json.dumps(r))
    lab3 = s.connect()
    r,_ = lab3.call("events.subscribe", {"labels":{"team":"blue"}})
    print("SUB label3:", json.dumps(r))

    # events for both terminals; label subscriber must only hear ta
    ctl.call("terminal.label", {"terminal": tb, "labels":{"k":"1"}})
    ctl.call("terminal.label", {"terminal": ta, "labels":{"k":"2"}})
    print("LABEL EVENT:", json.dumps(lab.read_line()))
    print("ADDR EVENT-B?", json.dumps(sub.read_line()))

    # address filter isolation: b changed first? read sub for tb
    subb = s.connect()
    r,_ = subb.call("events.subscribe", {"terminal": tb})
    ctl.call("terminal.label", {"terminal": ta, "labels":{"q":"1"}})
    ctl.call("terminal.label", {"terminal": tb, "labels":{"q":"2"}})
    print("ADDR-SUB-B (expect tb):", json.dumps(subb.read_line()))

    # unknown terminal
    bad = s.connect()
    r,_ = bad.call("events.subscribe", {"terminal":"t99"})
    print("UNKNOWN:", json.dumps(r))

    # children_of
    child, _ = ctl.call("terminal.run", {"argv":["sleep","100"], "parent": ta})
    print("CHILD:", json.dumps(child["result"])[:300])
    kids = s.connect()
    r,_ = kids.call("events.subscribe", {"children_of": ta})
    print("SUB kids:", json.dumps(r))
    ctl.call("terminal.label", {"terminal": ta, "labels":{"z":"1"}})
    ctl.call("terminal.label", {"terminal": child["result"]["address"], "labels":{"z":"2"}})
    print("KIDS (expect child):", json.dumps(kids.read_line()))
finally:
    print("STOP:", s.stop())
    s.close()
