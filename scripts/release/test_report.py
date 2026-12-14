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


if __name__ == '__main__':
    unittest.main()
