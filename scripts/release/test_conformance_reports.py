import hashlib
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name('conformance_reports.py')
CORE = 'd21484342a1431b018f41e753b328ad049983649'


class ConformanceReportsTest(unittest.TestCase):
    def run_reports(self, outputs, method='hello'):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            scripts = root / 'scripts/conformance'
            scripts.mkdir(parents=True)
            for name, (output, code) in outputs.items():
                (scripts / (name + '.py')).write_text('import sys\nprint(' + repr(output) + ')\nsys.exit(' + str(code) + ')\n')
            (root / 'docs/inventory').mkdir(parents=True)
            (root / 'docs/inventory/official-tests.tsv').write_text('test_id\ncase\n')
            (root / 'schema').mkdir()
            (root / 'schema/hc.openrpc.json').write_text(json.dumps({'methods': [{'name': method}]}))
            (root / 'upstream.lock').write_text('core:\n  commit: ' + CORE + '\n  schema:\n    sha256: ' + 'b' * 64 + '\n  wire_spec:\n    path: schema/README.md\n    sha256: ' + 'c' * 64 + '\n')
            run = subprocess.run([sys.executable, str(SCRIPT), '--root', str(root)], capture_output=True, text=True)
            files = {p.name: json.loads(p.read_text()) for p in (root / 'build/release-conformance').glob('*.json')}
            files['summary.md'] = (root / 'build/release-conformance/summary.md').read_text()
            return run, files

    def reports(self):
        rpc = {'core_commit': CORE, 'schema_sha256': 'b' * 64, 'methods': {'hello': {'status': 'passed', 'evidence': [{'result': 'passed', 'scope': 'full'}]}}, 'passed': ['hello'], 'partial': [], 'unmapped': []}
        wire = {'source': {'commit': CORE, 'path': 'schema/README.md', 'sha256': 'c' * 64}, 'categories': {'frames': True, 'events': True, 'capabilities': True, 'streams': True}, 'blockers': [], 'obligations': {'frames.data': {'status': 'passed', 'evidence': [{'result': 'passed', 'scope': 'full'}]}}}
        official = {'inventory_sha256': hashlib.sha256(b'test_id\ncase\n').hexdigest(), 'counts': {'passed': 1}, 'cases': {'case': {'class': 'A', 'status': 'passed', 'evidence': {'scope': 'full', 'results': [{'result': 'passed'}]}}}}
        wire['obligations'] = {category + '.data': {'category': category, 'status': 'passed', 'evidence': [{'result': 'passed', 'scope': 'full'}]} for category in wire['categories']}
        payload = {'suite': 'jvmTest', 'core_commit': CORE, 'schema_sha256': 'b' * 64,
                   'methods': {'hello': {'status': 'passed', 'scope': 'full',
                                         'tests': [{'class': 'A', 'test': 'a', 'status': 'passed'}],
                                         'contract': {'status': 'passed', 'fixture_sha256': 'd' * 64,
                                                      'reviewed_fixture_sha256': 'd' * 64}}}}
        return {'report': (json.dumps(rpc), 0), 'wire_report': (json.dumps(wire), 0),
                'official_report': (json.dumps(official), 0), 'payload_report': (json.dumps(payload), 0)}

    def test_all_pass_and_mismatch_fails_without_short_circuit(self):
        reports = self.reports()
        run, files = self.run_reports(reports)
        self.assertEqual(0, run.returncode, run.stdout + run.stderr)
        self.assertEqual({'rpc.json', 'wire.json', 'official.json', 'payload.json', 'summary.json', 'summary.md'}, set(files))
        self.assertEqual('passed', files['summary.json']['reports']['payload']['status'])
        self.assertIn('[payload.json](payload.json)', files['summary.md'])
        wire = json.loads(reports['wire_report'][0]); wire['source']['commit'] = '0' * 40
        reports['wire_report'] = (json.dumps(wire), 0)
        run, files = self.run_reports(reports)
        self.assertNotEqual(0, run.returncode)
        self.assertEqual('incomplete', files['summary.json']['reports']['wire']['status'])
        self.assertEqual('passed', files['summary.json']['reports']['official']['status'])

    def test_payload_failures_do_not_pass_or_change_rpc_coverage(self):
        for scenario in ('invalid-json', 'missing-xml', 'wrong-digest', 'partial', 'nonzero'):
            with self.subTest(scenario=scenario):
                reports = self.reports()
                payload = json.loads(reports['payload_report'][0])
                row = payload['methods']['hello']
                if scenario == 'invalid-json':
                    reports['payload_report'] = ('{', 0)
                else:
                    if scenario == 'missing-xml': row['tests'][0]['status'] = 'missing'
                    if scenario == 'wrong-digest': row['contract']['fixture_sha256'] = 'e' * 64
                    if scenario == 'partial': row['scope'] = 'partial'
                    reports['payload_report'] = (json.dumps(payload), 1 if scenario == 'nonzero' else 0)
                run, files = self.run_reports(reports)
                self.assertNotEqual(0, run.returncode)
                self.assertEqual('incomplete', files['summary.json']['reports']['payload']['status'])
                self.assertEqual('passed', files['summary.json']['reports']['rpc']['status'])

    def test_markdown_reports_gaps_safely_and_deterministically(self):
        reports = self.reports()
        rpc = json.loads(reports['report'][0])
        rpc['methods']['hello']['status'] = 'partial'
        rpc['methods']['hello']['evidence'][0]['result'] = 'failed'
        rpc['methods']['<script>|`'] = rpc['methods'].pop('hello')
        reports['report'] = (json.dumps(rpc), 1)
        run, files = self.run_reports(reports, '<script>|`')
        _, again = self.run_reports(reports, '<script>|`')
        md = files['summary.md']
        self.assertNotEqual(0, run.returncode)
        self.assertEqual(md, again['summary.md'])
        self.assertIn(CORE, md)
        self.assertIn('partial', md)
        self.assertIn('failed', md)
        self.assertIn('&lt;script&gt;|&#96;', md)
        self.assertNotIn('<script>', md)
        self.assertIn('[rpc.json](rpc.json)', md)

    def test_markdown_pass_and_disappeared_report(self):
        reports = self.reports()
        run, files = self.run_reports(reports)
        self.assertEqual(0, run.returncode)
        self.assertIn('passed', files['summary.md'])
        del reports['report']
        run, files = self.run_reports(reports)
        self.assertNotEqual(0, run.returncode)
        self.assertIn('invalid', files['summary.md'])
        self.assertIn('hello', files['summary.md'])

    def test_malformed_report_does_not_leak_text_into_markdown(self):
        reports = self.reports()
        reports['report'] = ('{ secret-token <script>\ntraceback', 1)
        run, files = self.run_reports(reports)
        self.assertNotEqual(0, run.returncode)
        self.assertIn('<code>hello</code>', files['summary.md'])
        self.assertNotIn('secret-token', files['summary.md'])
        self.assertNotIn('traceback', files['summary.md'])

    def test_unmapped_skipped_and_invalid_rows_are_not_promoted(self):
        for status in ('unmapped', 'skipped', ['not', 'a', 'status']):
            reports = self.reports()
            rpc = json.loads(reports['report'][0])
            rpc['methods']['hello']['status'] = status
            reports['report'] = (json.dumps(rpc), 1)
            run, files = self.run_reports(reports)
            self.assertNotEqual(0, run.returncode)
            self.assertIn('- ' + (status if isinstance(status, str) else 'invalid') + ':\n  - <code>hello</code>', files['summary.md'])

    def test_wire_category_coverage_and_official_counts_are_checked(self):
        for name in ('wire_report', 'official_report'):
            reports = self.reports()
            data = json.loads(reports[name][0])
            if name == 'wire_report':
                del data['obligations']['events.data']
            else:
                data['counts']['passed'] = True
            reports[name] = (json.dumps(data), 0)
            run, _ = self.run_reports(reports)
            self.assertNotEqual(0, run.returncode, name)

    def test_malformed_contradictory_missing_and_failure_never_pass(self):
        for kind in ('malformed', 'contradiction', 'missing', 'nonzero'):
            reports = self.reports()
            if kind == 'malformed': reports['report'] = ('{', 0)
            if kind == 'missing': del reports['report']
            if kind == 'nonzero': reports['report'] = (reports['report'][0], 1)
            if kind == 'contradiction':
                rpc = json.loads(reports['report'][0]); rpc['methods']['hello']['status'] = 'partial'
                reports['report'] = (json.dumps(rpc), 0)
            run, files = self.run_reports(reports)
            self.assertNotEqual(0, run.returncode, kind)
            self.assertEqual('incomplete', files['summary.json']['reports']['rpc']['status'])
            self.assertIn('official.json', files)


if __name__ == '__main__':
    unittest.main()
