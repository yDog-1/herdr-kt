import hashlib
import json
import shutil
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
FIXTURE = Path('src/jvmTest/resources/contracts/templates-list.json')
EVIDENCE = Path('scripts/conformance/payload-evidence.json')
GATE = Path('scripts/conformance/payload_report.py')
PRODUCER = Path('scripts/validate_templates_contract.py')
METHOD = 'templates.list'
CLASS = 'jp.ydog.herdr.kt.session.TemplatesPayloadContractTest'
TESTS = ('decodesAllTemplateFieldsAndExtensions[jvm]', 'decodesEmptyTemplates[jvm]',
         'rejectsInvalidResultsAndRequiredFields[jvm]', 'exposesJsonRpcErrorEnvelope[jvm]')


class PayloadReportTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        for path in ('upstream.lock', 'schema/hc.openrpc.json', FIXTURE, GATE, PRODUCER,
                     'scripts/conformance/junit.py', 'scripts/rpc_codegen.py'):
            (self.root / path).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / path, self.root / path)
        self.fixture = self.root / FIXTURE
        self.data = json.loads(self.fixture.read_bytes())
        self.data['emptyResult'] = {'templates': []}
        self.fixture.write_text(json.dumps(self.data))
        self.results = self.root / 'jvmTest'
        self.results.mkdir()
        self.write_junit()

    def write_junit(self, outcomes=None, *, classname=CLASS):
        outcomes = outcomes if outcomes is not None else dict.fromkeys(TESTS)
        counts = dict(tests=len(outcomes), failures=0, errors=0, skipped=0)
        suite = ET.Element('testsuite')
        for test, outcome in outcomes.items():
            case = ET.SubElement(suite, 'testcase', classname=classname, name=test)
            if outcome:
                ET.SubElement(case, outcome)
                counts[{'failure': 'failures', 'skipped': 'skipped'}[outcome]] += 1
        suite.attrib.update({name: str(count) for name, count in counts.items()})
        ET.ElementTree(suite).write(self.results / 'TEST-templates.xml')

    def reviewed_mapping(self):
        mapping = json.loads((ROOT / EVIDENCE).read_bytes())
        mapping['methods'][METHOD]['fixture_sha256'] = hashlib.sha256(self.fixture.read_bytes()).hexdigest()
        return mapping

    def write_mapping(self, mapping):
        (self.root / EVIDENCE).write_text(json.dumps(mapping))

    def gate(self, exit_code=1):
        run = subprocess.run([sys.executable, GATE, '--results', self.results],
                             cwd=self.root, capture_output=True, text=True)
        self.assertEqual(exit_code, run.returncode, run.stderr or run.stdout)
        return json.loads(run.stdout)

    def test_producer_rejects_invalid_empty_result(self):
        self.data['emptyResult'] = {'templates': None}
        self.fixture.write_text(json.dumps(self.data))
        run = subprocess.run([sys.executable, PRODUCER, self.fixture],
                             cwd=self.root, capture_output=True, text=True)
        self.assertEqual('', run.stdout)
        self.assertNotEqual(0, run.returncode, 'producer accepted the invalid empty result')

    def test_all_pinned_methods_are_reported_and_valid_template_evidence_passes(self):
        self.write_mapping(self.reviewed_mapping())
        report = self.gate()
        self.assertEqual('d21484342a1431b018f41e753b328ad049983649', report['core_commit'])
        schema = json.loads((ROOT / 'schema/hc.openrpc.json').read_bytes())
        self.assertEqual({method['name'] for method in schema['methods']}, set(report['methods']))
        self.assertEqual('unmapped', report['methods']['hello']['status'])
        row = report['methods'][METHOD]
        self.assertEqual('passed', row['status'])
        self.assertEqual('passed', row['contract']['status'])
        self.assertEqual(hashlib.sha256(self.fixture.read_bytes()).hexdigest(), row['contract']['fixture_sha256'])
        self.assertEqual(dict.fromkeys(TESTS, 'passed'), {case['test']: case['status'] for case in row['tests']})

    def test_skips_failures_and_absent_ids_are_not_passes(self):
        self.write_mapping(self.reviewed_mapping())
        passing, skipped, failed, missing = TESTS
        self.write_junit({passing: None, skipped: 'skipped', failed: 'failure'})
        row = self.gate()['methods'][METHOD]
        self.assertEqual('incomplete', row['status'])
        self.assertEqual({passing: 'passed', skipped: 'skipped', failed: 'failed', missing: 'missing'},
                         {case['test']: case['status'] for case in row['tests']})
        self.write_junit(classname='other.TemplatesPayloadContractTest')
        self.assertEqual({'missing'}, {case['status'] for case in self.gate()['methods'][METHOD]['tests']})
        (self.results / 'TEST-templates.xml').unlink()
        self.assertEqual({'missing'}, {case['status'] for case in self.gate()['methods'][METHOD]['tests']})

    def test_partial_review_does_not_become_full(self):
        mapping = self.reviewed_mapping()
        mapping['methods'][METHOD]['scope'] = 'partial'
        self.write_mapping(mapping)
        self.assertEqual('partial', self.gate()['methods'][METHOD]['status'])

    def test_fixture_must_match_reviewed_content_even_if_still_valid(self):
        self.write_mapping(self.reviewed_mapping())
        self.assertEqual('passed', self.gate()['methods'][METHOD]['status'])
        self.fixture.write_bytes(self.fixture.read_bytes() + b'\n')
        row = self.gate()['methods'][METHOD]
        self.assertEqual('incomplete', row['status'])
        self.assertNotEqual(row['contract']['fixture_sha256'], row['contract']['reviewed_fixture_sha256'])

    def test_validator_reruns_and_rejects_bad_or_corrupt_fixture_even_with_matching_hash(self):
        self.write_mapping(self.reviewed_mapping())
        self.assertEqual('passed', self.gate()['methods'][METHOD]['status'])
        no_empty = {key: value for key, value in self.data.items() if key != 'emptyResult'}
        bad_fixtures = ('{', json.dumps(no_empty), json.dumps(self.data | {'emptyResult': {'templates': None}}),
                        json.dumps(self.data | {'params': {'unknown': 1}}),
                        json.dumps(self.data | {'invalidResults': [{'templates': []}]}))
        for invalid in bad_fixtures:
            with self.subTest(fixture=invalid):
                self.fixture.write_text(invalid)
                self.write_mapping(self.reviewed_mapping())
                row = self.gate()['methods'][METHOD]
                self.assertEqual('incomplete', row['status'])
                self.assertEqual('failed', row['contract']['status'])
                self.assertEqual(row['contract']['fixture_sha256'], row['contract']['reviewed_fixture_sha256'])

    def test_unknown_method_or_pass_marker_in_mapping_is_an_input_error(self):
        for change, diagnostic in (({'methods': {'not.a.method': {}}}, 'unknown payload evidence method'),
                                   ({'pass': True}, 'invalid payload evidence mapping')):
            with self.subTest(change=change):
                self.write_mapping(self.reviewed_mapping() | change)
                report = self.gate(exit_code=2)
                self.assertIn(diagnostic, report['error'])
                self.assertEqual('unmapped', report['methods'][METHOD]['status'])

    def test_new_pinned_method_is_a_gap_without_reviewed_evidence(self):
        path = self.root / 'schema/hc.openrpc.json'
        document = json.loads(path.read_bytes())
        templates = next(method for method in document['methods'] if method['name'] == METHOD)
        original = hashlib.sha256(path.read_bytes()).hexdigest()
        lock = self.root / 'upstream.lock'
        pin = lock.read_text()
        mapping = self.reviewed_mapping()
        mapping['methods'] = {METHOD: mapping['methods'][METHOD]}
        for methods, code in (([templates], 0), ([templates, templates | {'name': 'rpc.added'}], 1)):
            path.write_text(json.dumps(document | {'methods': methods}))
            digest = hashlib.sha256(path.read_bytes()).hexdigest()
            lock.write_text(pin.replace(original, digest))
            self.write_mapping(mapping | {'schema_sha256': digest})
            report = self.gate(exit_code=code)
            self.assertEqual('passed', report['methods'][METHOD]['status'])
            if code:
                self.assertEqual('unmapped', report['methods']['rpc.added']['status'])

    def test_schema_content_must_match_upstream_lock(self):
        schema = self.root / 'schema/hc.openrpc.json'
        schema.write_bytes(schema.read_bytes() + b'\n')
        self.assertIn('SHA-256 mismatch', self.gate(exit_code=2)['error'])


if __name__ == '__main__':
    unittest.main()
