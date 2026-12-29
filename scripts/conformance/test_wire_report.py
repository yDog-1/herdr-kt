import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name('wire_report.py')


class WireReportTest(unittest.TestCase):
    def run_report(self, manifest, xml):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'manifest.json').write_text(json.dumps(manifest))
            (root / 'TEST.xml').write_text(xml)
            result = subprocess.run([sys.executable, str(SCRIPT), '--manifest', str(root / 'manifest.json'), '--results', str(root)], capture_output=True, text=True)
            self.assertEqual('', result.stderr)
            return result.returncode, json.loads(result.stdout)

    def manifest(self):
        return {'source': {'commit': 'fixture', 'path': 'fixture', 'sha256': '0' * 64}, 'inventory_complete': True, 'categories': {'frames': True, 'events': True, 'capabilities': True, 'streams': True}, 'obligations': [{'id': category + '.data', 'category': category, 'description': 'data', 'evidence': [{'class': 'C', 'test': 'works', 'scope': 'full', 'assertion': 'data works'}]} for category in ('frames', 'events', 'capabilities', 'streams')]}

    def xml(self, cases, tests=1, skipped=0):
        return f'<testsuite tests="{tests}" failures="0" errors="0" skipped="{skipped}">{cases}</testsuite>'

    def test_full_partial_missing_and_skipped(self):
        manifest = self.manifest()
        passed = self.xml('<testcase classname="C" name="works"/>')
        code, out = self.run_report(manifest, passed)
        self.assertEqual((0, 'passed'), (code, out['obligations']['frames.data']['status']))
        manifest['obligations'][0]['evidence'][0]['scope'] = 'partial'
        code, out = self.run_report(manifest, passed)
        self.assertEqual((1, 'partial'), (code, out['obligations']['frames.data']['status']))
        code, out = self.run_report(manifest, self.xml('<testcase classname="C" name="other"/>'))
        self.assertEqual((1, 'missing'), (code, out['obligations']['frames.data']['evidence'][0]['result']))
        code, out = self.run_report(manifest, self.xml('<testcase classname="C" name="works"><skipped/></testcase>', skipped=1))
        self.assertEqual((1, 'skipped'), (code, out['obligations']['frames.data']['evidence'][0]['result']))

    def test_failed_case_and_invalid_counts(self):
        manifest = self.manifest()
        case = '<testcase classname="C" name="works"><failure>bad</failure></testcase>'
        xml = '<testsuite tests="1" failures="1" errors="0" skipped="0">' + case + '</testsuite>'
        code, out = self.run_report(manifest, xml)
        self.assertEqual((1, 'failed'), (code, out['obligations']['frames.data']['evidence'][0]['result']))
        code, out = self.run_report(manifest, self.xml(case))
        self.assertEqual(2, code)
        self.assertEqual({'error'}, set(out))
        self.assertIn('invalid testsuite count:', out['error'])
        self.assertTrue(out['error'].endswith(' failures'))

    def test_duplicate_id_and_duplicate_xml_invalid(self):
        manifest = self.manifest()
        manifest['obligations'].append(manifest['obligations'][0])
        self.assertEqual(2, self.run_report(manifest, self.xml('<testcase classname="C" name="works"/>'))[0])
        manifest = self.manifest()
        case = '<testcase classname="C" name="works"/>'
        self.assertEqual(2, self.run_report(manifest, self.xml(case + case, tests=2))[0])

    def test_rejects_arrays_with_the_expected_object_keys(self):
        xml = self.xml('<testcase classname="C" name="works"/>')
        for field in ('source', 'categories'):
            with self.subTest(field=field):
                manifest = self.manifest()
                manifest[field] = list(manifest[field])
                code, out = self.run_report(manifest, xml)
                self.assertEqual(2, code)
                self.assertEqual({'error'}, set(out))
                self.assertIsInstance(out['error'], str)

    def test_rejects_whitespace_test_identity(self):
        code, _ = self.run_report(self.manifest(), self.xml('<testcase classname=" " name="works"/>'))
        self.assertEqual(2, code)

    def test_incomplete_inventory_and_unknown_category(self):
        manifest = self.manifest()
        manifest['inventory_complete'] = False
        code, out = self.run_report(manifest, self.xml('<testcase classname="C" name="works"/>'))
        self.assertEqual(1, code)
        self.assertIn('inventory incomplete', out['blockers'])
        manifest['obligations'][0]['category'] = 'unknown'
        self.assertEqual(2, self.run_report(manifest, self.xml('<testcase classname="C" name="works"/>'))[0])


if __name__ == '__main__':
    unittest.main()
