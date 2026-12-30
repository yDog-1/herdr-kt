import hashlib
import json
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / 'scripts/release/conformance_reports.py'


class ConformanceReportsTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        for path in ('upstream.lock', 'schema/hc.openrpc.json', 'docs/inventory/official-tests.tsv',
                     'scripts/conformance/official-evidence.json', 'scripts/conformance/rpc-evidence.json',
                     'scripts/conformance/wire-evidence.json', 'scripts/build-03/jvm_core_required.tsv'):
            target = self.root / path
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / path, target)
        self.results = self.root / 'results'
        self.results.mkdir()
        self.required = self.root / 'scripts/build-03/jvm_core_required.tsv'
        self.required.write_text('C\tmandatory\n')
        self.xml()

    def xml(self, *, name='mandatory', outcome='', filename='TEST-C.xml'):
        (self.results / filename).write_text(
            f'<testsuite tests="1" failures="{int(outcome == "failure")}" errors="0" '
            f'skipped="{int(outcome == "skipped")}"><testcase classname="C" name="{name}">'
            + (f'<{outcome}/>' if outcome else '') + '</testcase></testsuite>')

    def aggregate(self, expected):
        run = subprocess.run([sys.executable, str(SCRIPT), '--root', str(self.root), '--results', str(self.results)],
                             capture_output=True, text=True)
        self.assertEqual(expected, run.returncode, run.stdout + run.stderr)
        out = self.root / 'build/release-conformance'
        self.assertEqual({'rpc.json', 'wire.json', 'official.json', 'summary.json'}, {p.name for p in out.iterdir()})
        summary = json.loads((out / 'summary.json').read_text())
        self.assertEqual(summary, json.loads(run.stdout))
        self.assertEqual(('passed', 'incomplete', 'invalid')[expected], summary['status'])
        return summary['reports'], json.loads((out / 'official.json').read_text())

    def test_current_valid_inputs_remain_incomplete_and_keep_details(self):
        reports, official = self.aggregate(1)
        for name in ('rpc', 'wire', 'official'):
            self.assertEqual('incomplete', reports[name]['status'])
        self.assertEqual('passed', reports['jvm_core']['status'])
        self.assertGreater(official['counts']['unmapped'], 0)
        self.assertGreater(official['counts']['missing'], 0)
        inventory = self.root / 'docs/inventory/official-tests.tsv'
        self.assertEqual(hashlib.sha256(inventory.read_bytes()).hexdigest(), official['inventory_sha256'])

    def test_required_missing_skipped_and_failed_are_incomplete(self):
        for outcome in ('missing', 'skipped', 'failure'):
            with self.subTest(outcome=outcome):
                if outcome == 'missing':
                    self.xml(name='unrelated')
                else:
                    self.xml(outcome=outcome)
                reports, _ = self.aggregate(1)
                self.assertEqual('incomplete', reports['jvm_core']['status'])
                self.assertEqual('failed' if outcome == 'failure' else outcome,
                                 reports['jvm_core']['nonpassing'][0]['result'])
        (self.results / 'TEST-C.xml').unlink()
        reports, _ = self.aggregate(1)
        self.assertEqual('missing', reports['jvm_core']['nonpassing'][0]['result'])

    def test_missing_required_assertion_is_incomplete_even_when_mandatory_xml_passes(self):
        schema = json.loads((self.root / 'schema/hc.openrpc.json').read_text())
        evidence = [dict(method=method['name'], scope='full', assertion='synthetic full coverage',
                         **{'class': 'C', 'test': 'mandatory'}) for method in schema['methods']]
        mapping = self.root / 'scripts/conformance/rpc-evidence.json'
        mapping.write_text(json.dumps(evidence))
        reports, _ = self.aggregate(1)
        self.assertEqual('passed', reports['rpc']['status'])
        evidence[0]['test'] = 'requiredAssertion'
        mapping.write_text(json.dumps(evidence))
        reports, _ = self.aggregate(1)
        self.assertEqual('passed', reports['jvm_core']['status'])
        self.assertEqual('incomplete', reports['rpc']['status'])
        rpc = json.loads((self.root / 'build/release-conformance/rpc.json').read_text())
        self.assertEqual('missing', rpc['methods'][evidence[0]['method']]['evidence'][0]['result'])

    def test_inventory_mismatch_is_invalid_even_without_xml(self):
        (self.results / 'TEST-C.xml').unlink()
        inventory = self.root / 'docs/inventory/official-tests.tsv'
        inventory.write_bytes(inventory.read_bytes() + b'\n')
        reports, official = self.aggregate(2)
        self.assertEqual('invalid', reports['official']['status'])
        self.assertIn('inventory SHA-256 mismatch', official['error'])
        self.assertEqual('incomplete', reports['wire']['status'])

    def test_malformed_xml_is_invalid(self):
        (self.results / 'TEST-C.xml').write_text('<unclosed>')
        reports, _ = self.aggregate(2)
        self.assertEqual('invalid', reports['jvm_core']['status'])

    def test_wire_pin_mismatch_is_invalid_even_with_coverage_gaps(self):
        manifest = self.root / 'scripts/conformance/wire-evidence.json'
        wire = json.loads(manifest.read_text())
        wire['source']['commit'] = 'a' * 40
        manifest.write_text(json.dumps(wire))
        reports, _ = self.aggregate(2)
        self.assertEqual('invalid', reports['wire']['status'])
        self.assertEqual('incomplete', reports['official']['status'])
