#!/usr/bin/env python3
"""Authorize only the dedicated push and identify the checked-out candidate."""
import json
import os
import re
import subprocess
import sys
from pathlib import Path

REPOSITORY = 'yDog-1/herdr-kt'
REF = 'refs/heads/rehearsal/issue-260'


def verify():
    if (os.environ['GITHUB_REPOSITORY'], os.environ['GITHUB_EVENT_NAME'], os.environ['GITHUB_REF']) != (
        REPOSITORY, 'push', REF
    ):
        raise ValueError('not the authorized repository push ref')
    sha = os.environ['GITHUB_SHA']
    if not re.fullmatch(r'[0-9a-f]{40}', sha) or sha == '0' * 40:
        raise ValueError('expected a full, nonzero push SHA')
    event = json.loads(Path(os.environ['GITHUB_EVENT_PATH']).read_text(encoding='utf-8'))
    if (not isinstance(event, dict) or event.get('ref') != REF or event.get('after') != sha
            or event.get('forced') is not False or event.get('deleted') is not False):
        raise ValueError('expected a non-forced, non-deletion push to the authorized ref at the event SHA')
    repository = event.get('repository')
    if not isinstance(repository, dict) or repository.get('full_name') != REPOSITORY:
        raise ValueError('push payload repository mismatch')
    if os.environ['GITHUB_WORKFLOW_SHA'] != sha:
        raise ValueError('workflow is not from the push SHA')
    head = subprocess.check_output(['git', 'rev-parse', '--verify', 'HEAD'], text=True).strip()
    if sha != head:
        raise ValueError('checkout SHA does not match the push')
    return sha


if __name__ == '__main__':
    try:
        print(f'sha={verify()}')
    except (KeyError, ValueError, OSError, subprocess.CalledProcessError) as error:
        sys.exit(f'Rehearsal provenance not established: {error}')
