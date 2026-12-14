import os
import subprocess
import sys
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name('verify_candidate.py')


class CandidateTest(unittest.TestCase):
    def test_requires_exact_full_lowercase_sha(self):
        sha = 'a' * 40
        for expected, code in [(sha, 0), (sha[:7], 1), ('b' * 40, 1), ('A' * 40, 1), ('', 1), (sha + '; echo injected', 1)]:
            with self.subTest(expected=expected):
                result = subprocess.run([sys.executable, str(SCRIPT)], env=dict(os.environ, EXPECTED_SHA=expected, GITHUB_SHA=sha), capture_output=True)
                self.assertEqual(code, result.returncode)
