#!/usr/bin/env python3
"""Reject designated synthetic credential markers in uploaded evidence."""
import html
import re
import sys
from pathlib import Path

from credential_xml_guard import MARKERS


def safe(text):
    for _ in range(8):
        if any(marker in text for marker in MARKERS):
            return False
        decoded = html.unescape(re.sub(r'\\u([0-9a-fA-F]{4})', lambda m: chr(int(m.group(1), 16)), text))
        if decoded == text:
            return True
        text = decoded
    return False


def check(paths):
    if not paths:
        return False
    for path in paths:
        if path.is_symlink() or not path.exists():
            return False
        if not safe(path.name):
            return False
        files = sorted(path.rglob('*')) if path.is_dir() else [path]
        if not files or not any(p.is_file() for p in files):
            return False
        for file in files:
            if not safe(str(file.relative_to(path.parent))) or file.is_symlink():
                return False
            if file.is_dir():
                continue
            if not file.is_file():
                return False
            content = file.read_text(encoding='utf-8')
            if not safe(content):
                return False
    return True


def main():
    try:
        ok = check([Path(arg) for arg in sys.argv[1:]])
    except (OSError, UnicodeError, ValueError):
        ok = False
    print('synthetic artifact credential guard: ' + ('pass' if ok else 'fail'))
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
