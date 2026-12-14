from pathlib import Path
import subprocess
import tempfile
import unittest

from report import evaluate

SCRIPT = Path(__file__).with_name('conformance-reports.sh')


class ReleaseReportTest(unittest.TestCase):
    def test_complete_evidence_passes(self):
        report = evaluate('abc', {'build': {'result': 'success', 'outputs': {'sha': 'abc'}}}, ['build'], {})
        self.assertEqual(report['status'], 'passed')

    def test_missing_stale_skipped_and_failed_do_not_pass(self):
        for needs in ({}, {'build': {'result': 'skipped', 'outputs': {'sha': 'abc'}}},
                      {'build': {'result': 'failure', 'outputs': {'sha': 'abc'}}},
                      {'build': {'result': 'success', 'outputs': {'sha': 'old'}}},
                      {'build': {'result': 'pending', 'outputs': {'sha': 'abc'}}}):
            with self.subTest(needs=needs):
                self.assertEqual(evaluate('abc', needs, ['build'], {})['status'], 'incomplete')

    def test_unwired_domain_blocks_even_when_jobs_pass(self):
        report = evaluate('abc', {'build': {'result': 'success', 'outputs': {'sha': 'abc'}}},
                          ['build'], {'official': 'not implemented'})
        self.assertEqual(report['status'], 'incomplete')
        self.assertEqual(report['blockers']['official'], 'not implemented')


class ConformanceReportsTest(unittest.TestCase):
    def test_both_reports_run_after_failure_and_missing_tools_fail(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            tools = root / 'scripts/conformance'
            tools.mkdir(parents=True)
            (tools / 'official_report.py').write_text('import sys\nprint("{\\"status\\":\\"incomplete\\"}")\nsys.exit(1)\n')
            (tools / 'wire_report.py').write_text('print("{\\"status\\":\\"passed\\"}")\n')
            run = subprocess.run(['bash', str(SCRIPT)], cwd=root, text=True, capture_output=True)
            self.assertEqual(run.returncode, 1)
            self.assertIn('wire report (exit 0)', run.stdout)
            (tools / 'official_report.py').unlink()
            run = subprocess.run(['bash', str(SCRIPT)], cwd=root, text=True, capture_output=True)
            self.assertEqual(run.returncode, 1)
            self.assertIn('official report tool missing', run.stdout)
            self.assertIn('wire report (exit 0)', run.stdout)


if __name__ == '__main__':
    unittest.main()
