import hashlib
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name('conformance_reports.py')


class ConformanceReportsTest(unittest.TestCase):
    def run_reports(self, outputs):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            scripts = root / 'scripts/conformance'
            scripts.mkdir(parents=True)
            for name, (output, code) in outputs.items():
                (scripts / (name + '.py')).write_text('import sys\nprint(' + repr(output) + ')\nsys.exit(' + str(code) + ')\n')
            (root / 'docs/inventory').mkdir(parents=True)
            (root / 'docs/inventory/official-tests.tsv').write_text('test_id\ncase\n')
            (root / 'schema').mkdir()
            (root / 'schema/hc.openrpc.json').write_text(json.dumps({'methods': [{'name': 'hello'}]}))
            (root / 'upstream.lock').write_text('core:\n  commit: ' + 'a' * 40 + '\n  schema:\n    sha256: ' + 'b' * 64 + '\n  wire_spec:\n    path: schema/README.md\n    sha256: ' + 'c' * 64 + '\n')
            run = subprocess.run([sys.executable, str(SCRIPT), '--root', str(root)], capture_output=True, text=True)
            files = {p.name: json.loads(p.read_text()) for p in (root / 'build/release-conformance').glob('*.json')}
            return run, files

    def reports(self):
        rpc = {'core_commit': 'a' * 40, 'schema_sha256': 'b' * 64, 'methods': {'hello': {'status': 'passed', 'evidence': [{'result': 'passed', 'scope': 'full'}]}}, 'passed': ['hello'], 'partial': [], 'unmapped': []}
        wire = {'source': {'commit': 'a' * 40, 'path': 'schema/README.md', 'sha256': 'c' * 64}, 'categories': {'frames': True, 'events': True, 'capabilities': True, 'streams': True}, 'blockers': [], 'obligations': {'frames.data': {'status': 'passed', 'evidence': [{'result': 'passed', 'scope': 'full'}]}}}
        official = {'inventory_sha256': hashlib.sha256(b'test_id\ncase\n').hexdigest(), 'counts': {'passed': 1}, 'cases': {'case': {'class': 'A', 'status': 'passed', 'evidence': {'scope': 'full', 'results': [{'result': 'passed'}]}}}}
        wire['obligations'] = {category + '.data': {'category': category, 'status': 'passed', 'evidence': [{'result': 'passed', 'scope': 'full'}]} for category in wire['categories']}
        return {'report': (json.dumps(rpc), 0), 'wire_report': (json.dumps(wire), 0), 'official_report': (json.dumps(official), 0)}

    def test_all_pass_and_mismatch_fails_without_short_circuit(self):
        reports = self.reports()
        run, files = self.run_reports(reports)
        self.assertEqual(0, run.returncode, run.stdout + run.stderr)
        self.assertEqual({'rpc.json', 'wire.json', 'official.json', 'summary.json'}, set(files))
        wire = json.loads(reports['wire_report'][0]); wire['source']['commit'] = '0' * 40
        reports['wire_report'] = (json.dumps(wire), 0)
        run, files = self.run_reports(reports)
        self.assertNotEqual(0, run.returncode)
        self.assertEqual('incomplete', files['summary.json']['reports']['wire']['status'])
        self.assertEqual('passed', files['summary.json']['reports']['official']['status'])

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
