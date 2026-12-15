"""Local stdio fixture: a generation-1 peer without selected methods."""

import json
import os
import struct
import sys

FRAME = struct.Struct('<IBI')
CORE = {'id': 'fixture-no-doc', 'name': 'fixture-no-doc'}
VERSION = '0.1.23-fixture'
IN, OUT = sys.stdin.buffer, sys.stdout.buffer


def reply(request, **fields):
    return json.dumps({'jsonrpc': '2.0', 'id': request['id'], **fields}).encode()


hello = json.loads(IN.readline())
assert hello['method'] == 'hello' and hello['params']['generation'] == 1
framed = hello['params'].get('framed', False)
OUT.write(reply(hello, result={
    'generation': 1, 'version': VERSION, 'core': CORE, 'framed': framed,
    'methods': ['hello', 'events.subscribe', 'server.status'], 'features': [],
}) + b'\n')
OUT.flush()

while framed and (header := IN.read(FRAME.size)):
    channel, kind, length = FRAME.unpack(header)
    payload = IN.read(length)
    if channel != 0 or kind != 0:
        continue
    request = json.loads(payload)
    method = request['method']
    if method == 'events.subscribe':
        response = reply(request, result={'channel': 1, 'seq': 0, 'terminals': []})
    elif method == 'server.status':
        response = reply(request, result={
            'core': CORE, 'version': VERSION, 'pid': os.getpid(), 'uptime_ms': 0,
            'holders': 0, 'live': 0, 'finished': 0,
        })
    else:
        expected = {
            'doc.get': {'name': 'notes'},
            'doc.set': {'name': 'notes', 'value': None, 'version': 0},
            'terminal.keep': {'terminal': 't1', 'keep': True},
            'terminal.kill': {'terminal': 't1'},
            'terminal.label': {'terminal': 't1', 'labels': {'team': 'ops'}},
            'terminal.read': {'terminal': 't1'},
            'terminal.rm': {'terminal': 't1'},
        }
        assert request['params'] == expected[method]
        response = reply(request, error={
            'code': -32601, 'message': f'unknown method "{method}"',
            'data': {'kind': 'unknown_method', 'hint': 'see `hc schema`'},
        })
    OUT.write(FRAME.pack(0, 0, len(response)) + response)
    OUT.flush()
