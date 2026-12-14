#!/usr/bin/env python3
"""Run with CONTRACT_FIXTURES set to the fixture directory before integration."""

import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
VALIDATOR = ROOT / 'scripts/validate_rpc_payload_contracts.py'
FIXTURES = Path(os.environ.get('CONTRACT_FIXTURES', ROOT / 'src/jvmTest/resources/contracts'))


class ContractValidatorTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.fixtures = Path(self.tmp.name) / 'fixtures'
        shutil.copytree(FIXTURES, self.fixtures)

    def run_validator(self):
        return subprocess.run([sys.executable, str(VALIDATOR), str(self.fixtures)],
                              text=True, capture_output=True)

    def test_pinned_fixtures_pass(self):
        result = self.run_validator()
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_missing_method_fails(self):
        path = self.fixtures / 'storage-rpc.json'
        data = json.loads(path.read_text())
        del data['doc.get']
        path.write_text(json.dumps(data))
        result = self.run_validator()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('unexpected storage fixture methods', result.stderr)

    def test_wrong_positive_type_fails(self):
        path = self.fixtures / 'templates-list.json'
        data = json.loads(path.read_text())
        data['validResult']['templates'] = 'not an array'
        path.write_text(json.dumps(data))
        result = self.run_validator()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("'not an array' is not of type 'array'", result.stderr)


if __name__ == '__main__':
    unittest.main()
