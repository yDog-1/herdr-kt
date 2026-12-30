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

    def aggregate(self, expected, *, fixture_inventory_digest=None):
        command = [sys.executable, str(SCRIPT)]
        if fixture_inventory_digest is not None:
            # Pin the synthetic inventory in the test process only; the CLI has no digest override.
            command = [sys.executable, '-c',
                       'import runpy, sys; sys.path.insert(0, sys.argv.pop(1)); '
                       'import official_report; official_report.INVENTORY_SHA256 = sys.argv.pop(1); '
                       'runpy.run_path(sys.argv.pop(1), run_name="__main__")',
                       str(ROOT / 'scripts/conformance'), fixture_inventory_digest, str(SCRIPT)]
        run = subprocess.run([*command, '--root', str(self.root), '--results', str(self.results)],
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

    def full_rpc_evidence(self):
        schema = json.loads((self.root / 'schema/hc.openrpc.json').read_text())
        return [{'method': method['name'], 'scope': 'full', 'assertion': 'synthetic full coverage',
                 'class': 'C', 'test': 'mandatory'} for method in schema['methods']]

    def test_complete_synthetic_evidence_passes_all_reports(self):
        mapping = self.root / 'scripts/conformance'
        (mapping / 'rpc-evidence.json').write_text(json.dumps(self.full_rpc_evidence()))

        wire_path = mapping / 'wire-evidence.json'
        wire = json.loads(wire_path.read_text())
        wire['inventory_complete'] = True
        wire['categories'] = dict.fromkeys(wire['categories'], True)
        wire['obligations'] = [
            {'id': category + '.fixture', 'category': category, 'description': 'synthetic obligation',
             'evidence': [{'class': 'C', 'test': 'mandatory', 'scope': 'full', 'assertion': 'synthetic assertion'}]}
            for category in wire['categories']
        ]
        wire_path.write_text(json.dumps(wire))

        inventory = self.root / 'docs/inventory/official-tests.tsv'
        header = inventory.read_text().splitlines()[0]
        case = 'Core:fixture.rs::witness'
        source_digest = 'a' * 64
        row = ('Core', case, 'fixture.rs', 'witness', source_digest, 'A', 'synthetic case', '-', 'false', '-', '-')
        inventory.write_text(header + '\n' + '\t'.join(row) + '\n')
        official = {'version': 1, 'entries': [
            {'test_id': case, 'file_sha256': source_digest, 'scope': 'full', 'exclusions': [],
             'assertions': [{'assertion': 'synthetic assertion', 'tests': [{'class': 'C', 'test': 'mandatory'}]}]}
        ]}
        (mapping / 'official-evidence.json').write_text(json.dumps(official))
        reports, official_report = self.aggregate(0, fixture_inventory_digest=hashlib.sha256(inventory.read_bytes()).hexdigest())
        self.assertEqual({'jvm_core': 'passed', 'rpc': 'passed', 'wire': 'passed', 'official': 'passed'},
                         {name: report['status'] for name, report in reports.items()})
        self.assertEqual({'passed': 1}, official_report['counts'])

    def test_duplicate_rpc_keys_are_invalid_without_losing_other_reports(self):
        mapping = self.root / 'scripts/conformance/rpc-evidence.json'
        for key, earlier in (('scope', 'partial'), ('test', 'absent')):
            with self.subTest(key=key):
                encoded = json.dumps(self.full_rpc_evidence())
                mapping.write_text(encoded.replace('[{', '[{' + json.dumps(key) + ': ' + json.dumps(earlier) + ', ', 1))
                reports, official = self.aggregate(2)
                self.assertEqual('invalid', reports['rpc']['status'])
                self.assertIn(f'duplicate JSON key: {key}', reports['rpc']['error'])
                self.assertEqual('passed', reports['jvm_core']['status'])
                self.assertEqual('incomplete', reports['wire']['status'])
                self.assertEqual('incomplete', reports['official']['status'])
                self.assertIn('cases', official)
                wire = json.loads((self.root / 'build/release-conformance/wire.json').read_text())
                self.assertIn('obligations', wire)

    def test_missing_required_assertion_is_incomplete_even_when_mandatory_xml_passes(self):
        evidence = self.full_rpc_evidence()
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

    def test_unknown_xml_encoding_replaces_existing_reports_with_invalid_input(self):
        self.aggregate(1)
        path = self.results / 'TEST-C.xml'
        path.write_bytes(b'<?xml version="1.0" encoding="not-a-codec"?>\n' + path.read_bytes())

        reports, official = self.aggregate(2)
        self.assertEqual({name: 'invalid' for name in ('jvm_core', 'rpc', 'wire', 'official')},
                         {name: report['status'] for name, report in reports.items()})
        error = reports['jvm_core']['error']
        self.assertIn('TEST-C.xml', error)
        self.assertIn('not-a-codec', error)
        self.assertEqual({'error': error}, official)
        out = self.root / 'build/release-conformance'
        for name in ('rpc', 'wire'):
            self.assertEqual({'error': error}, json.loads((out / (name + '.json')).read_text()))

    def test_wire_pin_mismatch_is_invalid_even_with_coverage_gaps(self):
        manifest = self.root / 'scripts/conformance/wire-evidence.json'
        wire = json.loads(manifest.read_text())
        wire['source']['commit'] = 'a' * 40
        manifest.write_text(json.dumps(wire))
        reports, _ = self.aggregate(2)
        self.assertEqual('invalid', reports['wire']['status'])
        self.assertEqual('incomplete', reports['official']['status'])
