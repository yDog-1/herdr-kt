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
from unittest.mock import patch

from scripts import validate_rpc_payload_contracts as contracts
from jsonschema.exceptions import ValidationError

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

    def test_exact_json_numbers_and_double_range(self):
        cases = [
            ('terminal-rpc.json', '"cell": [0, 4294967295]', '"cell": [0, 4294967295.0]', True),
            ('terminal-rpc.json', '"cell": [0, 4294967295]', '"cell": [0, 4294967294.9999999]', False),
            ('terminal-rpc.json', '"cell": [0, 4294967295]', '"cell": [0, 4294967295.0000001]', False),
            ('terminal-rpc.json', '"cell": [0, 4294967295]', '"cell": [0, 4294967296.0]', False),
            ('terminal-rpc.json', '"cell": [0, 4294967295]', '"cell": [0, 1e1000]', False),
            ('terminal-rpc.json', '"timeout": 0.25', '"timeout": 1e400', False),
            ('terminal-rpc.json', '"timeout": 0.25', '"timeout": NaN', False),
            ('terminal-rpc.json', '"timeout": 0.25', '"timeout": Infinity', False),
            ('terminal-rpc.json', '"timeout": 0.25', '"timeout": -Infinity', False),
            ('storage-rpc.json', '"value":-12.5', '"value":1e400', True),
        ]
        for filename, before, after, valid in cases:
            with self.subTest(value=after):
                path = self.fixtures / filename
                original = path.read_text()
                self.assertIn(before, original)
                path.write_text(original.replace(before, after, 1))
                result = self.run_validator()
                path.write_text(original)
                self.assertEqual(result.returncode == 0, valid, result.stderr)

    def test_unresolved_references_never_retrieve(self):
        document = {
            'methods': [{'name': 'test', 'paramStructure': 'by-name',
                         'params': [{'name': 'value', 'schema': {'$ref': 'https://example.invalid/schema'}}],
                         'result': {'schema': {'$ref': 'https://example.invalid/schema'}}}],
            'components': {},
        }
        params, result = contracts.validators(document, 'test')
        with patch('urllib.request.urlopen', side_effect=AssertionError('unexpected network access')) as retrieve:
            for validator, value in ((params, {'value': 1}), (result, 1)):
                with self.subTest(validator=validator.schema), self.assertRaises(Exception) as error:
                    validator.validate(value)
                self.assertNotIsInstance(error.exception, (AssertionError, ValidationError))
            retrieve.assert_not_called()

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
