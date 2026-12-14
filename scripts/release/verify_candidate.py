#!/usr/bin/env python3
import os
import re
import sys

expected = os.environ.get('EXPECTED_SHA', '')
actual = os.environ.get('GITHUB_SHA', '')
if not re.fullmatch(r'[0-9a-f]{40}', expected) or expected != actual:
    print('expected_sha must be the full workflow candidate SHA', file=sys.stderr)
    sys.exit(1)
