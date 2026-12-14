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

    def test_typed_contracts_require_same_candidate_conformance_success(self):
        blockers = {'typed_contracts': 'incomplete'}
        for result, actual, cleared in [('success', 'abc', True), ('success', 'old', False),
                                        ('failure', 'abc', False), ('skipped', 'abc', False)]:
            with self.subTest(result=result, actual=actual):
                needs = {'conformance': {'result': result, 'outputs': {'sha': actual}}}
                report = evaluate('abc', needs, ['conformance'], blockers)
                self.assertEqual('typed_contracts' not in report['blockers'], cleared)
        self.assertIn('typed_contracts', blockers)

    def test_unwired_domain_blocks_even_when_jobs_pass(self):
        report = evaluate('abc', {'build': {'result': 'success', 'outputs': {'sha': 'abc'}}},
                          ['build'], {'official': 'not implemented'})
        self.assertEqual(report['status'], 'incomplete')
        self.assertEqual(report['blockers']['official'], 'not implemented')


if __name__ == '__main__':
    unittest.main()
