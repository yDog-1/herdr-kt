#!/usr/bin/env python3
import os
import subprocess
import sys
import tempfile
from pathlib import Path

from lifecycle import download_pinned, pin


def main():
    command = sys.argv[1:]
    if command and command[0] == '--':
        command = command[1:]
    if not command:
        raise SystemExit('usage: with_pinned_core.py -- command [args...]')
    with tempfile.TemporaryDirectory(prefix='herdr-pinned-core-') as directory:
        _, _, url, checksum = pin()
        core = download_pinned(Path(directory), url, checksum)
        print(f'Verified official Core archive SHA-256 {checksum}', flush=True)
        env = os.environ.copy()
        env.update(HERDR_CORE_BIN=str(core), HERDR_SSH_E2E_CORE=str(core))
        return subprocess.run(command, env=env, check=False).returncode


if __name__ == '__main__':
    raise SystemExit(main())
