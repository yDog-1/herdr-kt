import hashlib
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name('report.py')


class ReportTest(unittest.TestCase):
    def run_report(self, methods, mapping, xml):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            schema = json.dumps({'methods': [{'name': name} for name in methods]}).encode()
            (root / 'schema.json').write_bytes(schema)
            (root / 'mapping.json').write_text(json.dumps(mapping))
            (root / 'results').mkdir()
            (root / 'results' / 'test.xml').write_text(xml)
            return subprocess.run([sys.executable, str(SCRIPT), '--schema', str(root / 'schema.json'),
                                   '--schema-sha256', hashlib.sha256(schema).hexdigest(),
                                   '--mapping', str(root / 'mapping.json'), '--results', str(root / 'results')],
                                  text=True, capture_output=True)

    def test_full_pass_and_gaps(self):
        entry = {'method': 'hello', 'class': 'Example', 'test': 'works', 'scope': 'full', 'assertion': 'typed result'}
        passing = '<testsuite tests="1" skipped="0" failures="0" errors="0"><testcase classname="Example" name="works"/></testsuite>'
        result = self.run_report(['hello'], [entry], passing)
        self.assertEqual(0, result.returncode, result.stderr + result.stdout)
        self.assertEqual(['hello'], json.loads(result.stdout)['passed'])
        for xml, status in [('<testsuite tests="0" skipped="0" failures="0" errors="0"/>', 'missing'),
                            ('<testsuite tests="1" skipped="0" failures="1" errors="0"><testcase classname="Example" name="works"><failure/></testcase></testsuite>', 'failed'),
                            ('<testsuite tests="1" skipped="1" failures="0" errors="0"><testcase classname="Example" name="works"><skipped/></testcase></testsuite>', 'skipped')]:
            with self.subTest(status=status):
                result = self.run_report(['hello'], [entry], xml)
                self.assertEqual(1, result.returncode, result.stderr)
                self.assertEqual(status, json.loads(result.stdout)['methods']['hello']['evidence'][0]['result'])
        entry['scope'] = 'partial'
        result = self.run_report(['hello', 'other'], [entry], passing)
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(['hello'], json.loads(result.stdout)['partial'])
        self.assertEqual(['other'], json.loads(result.stdout)['unmapped'])

    def test_rejects_false_green_xml(self):
        entry = {'method': 'hello', 'class': 'Example', 'test': 'works', 'scope': 'full', 'assertion': 'typed result'}
        suite = '<testsuite tests="1" skipped="0" failures="0" errors="0">{}</testsuite>'
        case = '<testcase classname="Example" name="works"{}/>'
        fixtures = {
            'conflicting status': suite.format(case.format(' status="failed"')),
            'contradictory count': suite.replace('failures="0"', 'failures="1"').format(case.format('')),
            'nested failure': suite.format('<testcase classname="Example" name="works"><wrapper><failure/></wrapper></testcase>'),
            'nested testcase': suite.format('<bogus>' + case.format('') + '</bogus>'),
            'missing count': suite.replace(' tests="1"', '').format(case.format('')),
            'invalid count': suite.replace('tests="1"', 'tests="-1"').format(case.format('')),
            'multiple outcomes': suite.format('<testcase classname="Example" name="works"><failure/><skipped/></testcase>'),
        }
        for label, xml in fixtures.items():
            with self.subTest(label=label):
                result = self.run_report(['hello'], [entry], xml)
                self.assertEqual(2, result.returncode, result.stderr + result.stdout)
                self.assertIn('report error:', result.stderr)
                self.assertIn('error', json.loads(result.stdout))

    def test_rejects_malformed_and_duplicates(self):
        entry = {'method': 'hello', 'class': 'Example', 'test': 'works', 'scope': 'full', 'assertion': 'typed result'}
        xml = '<testsuite tests="1" skipped="0" failures="0" errors="0"><testcase classname="Example" name="works"/></testsuite>'
        for methods, mapping, results in [(['hello', 'hello'], [entry], xml),
                                          (['hello'], [entry, entry], xml),
                                          (['hello'], [dict(entry, method='unknown')], xml),
                                          (['hello'], [entry], '<broken'),
                                          (['hello'], [entry], xml.replace('</testsuite>', '<testcase classname="Example" name="works"/></testsuite>'))]:
            with self.subTest(methods=methods, mapping=mapping, results=results):
                self.assertNotEqual(0, self.run_report(methods, mapping, results).returncode)


if __name__ == '__main__':
    unittest.main()
