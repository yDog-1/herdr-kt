"""A small alternate-screen program with 24 numbered lines and SGR wheel input."""

import os
import re
import sys
import tty

state = sys.argv[1]
rows = os.get_terminal_size().lines - 1
bottom = 24 - rows
top = bottom
pending = b''


def write(text):
    os.write(1, text.encode())


def draw():
    body = '\r\n'.join(f'line {i:02}' for i in range(top + 1, top + rows + 1))
    write(f'\x1b[H\x1b[2J{body}\r\nready:{state}')


fd = sys.stdin.fileno()
tty.setraw(fd)
write('\x1b[?1049h')
if state != 'no-mouse':
    write('\x1b[?1000h\x1b[?1006h')
    status = 'blocked:kind=permission' if state == 'blocked' else state
    write(f'\x1b]7501;state={status}\x1b\\')
draw()
while chunk := os.read(fd, 1024):
    pending += chunk
    while pending:
        if pending.startswith(b'q'):
            sys.exit(0)
        wheel = re.match(rb'\x1b\[<(64|65);\d+;\d+M', pending)
        if wheel is None:
            break
        top = max(0, min(bottom, top + (-1 if wheel[1] == b'64' else 1)))
        pending = pending[wheel.end():]
        draw()
