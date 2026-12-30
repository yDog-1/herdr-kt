#!/usr/bin/env python3
"""Emit job provenance only when dispatch input, event SHA and checkout agree."""
import os
import subprocess
import sys

from stable_report import SHA


def main():
    expected = os.environ.get('EXPECTED_SHA', '')
    event = os.environ.get('GITHUB_SHA', '')
    if not SHA.fullmatch(expected) or expected != event:
        print('expected_sha must be the full dispatch commit SHA', file=sys.stderr)
        return 2
    head = subprocess.run(['git', 'rev-parse', '--verify', 'HEAD'], text=True, capture_output=True)
    if head.returncode:
        print('candidate checkout unavailable', file=sys.stderr)
        return 1
    if head.stdout.strip() != expected:
        print('candidate checkout does not match expected_sha', file=sys.stderr)
        return 2
    print(f'sha={expected}')
    return 0


if __name__ == '__main__':
    sys.exit(main())
