import json
import os
import subprocess
import sys
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / 'stable_report.py'
SHA = '1' * 40
JOBS = ('candidate', 'build', 'jvm_core', 'ssh_e2e', 'distribution', 'android')


class StableReportTest(unittest.TestCase):
    def run_report(self, needs, code, sha=SHA):
        proc = subprocess.run([sys.executable, str(SCRIPT)], text=True, capture_output=True,
                              env={**os.environ, 'GITHUB_SHA': sha, 'RELEASE_NEEDS': needs})
        self.assertEqual(code, proc.returncode, proc.stdout + proc.stderr)
        return json.loads(proc.stdout)

    def test_successful_jobs_do_not_erase_outstanding_acceptance_blockers(self):
        needs = {name: {'result': 'success', 'outputs': {'sha': SHA}} for name in JOBS}
        report = self.run_report(json.dumps(needs), 1)
        self.assertEqual(SHA, report['sha'])
        self.assertEqual('incomplete', report['status'])
        self.assertTrue(report['blockers'])
        self.assertTrue(all(job['status'] == 'passed' for job in report['jobs'].values()))

    def test_missing_skipped_failed_or_wrong_candidate_jobs_do_not_pass(self):
        needs = {'build': {'result': 'skipped'}, 'jvm_core': {'result': 'failure'},
                 'ssh_e2e': {'result': 'success'},
                 'android': {'result': 'success', 'outputs': {'sha': '2' * 40}}}
        report = self.run_report(json.dumps(needs), 1)
        self.assertEqual('missing', report['jobs']['distribution']['result'])
        self.assertTrue(all(job['status'] == 'incomplete' for job in report['jobs'].values()))

    def test_invalid_candidate_and_malformed_job_input_are_invalid(self):
        for needs, sha in [('{}', 'main'), ('{', SHA), ('{"build":null}', SHA),
                           ('{"build":{"result":"success","outputs":[]}}', SHA),
                           ('{"build":{},"build":{}}', SHA)]:
            with self.subTest(needs=needs, sha=sha):
                self.assertEqual('invalid', self.run_report(needs, 2, sha)['status'])
