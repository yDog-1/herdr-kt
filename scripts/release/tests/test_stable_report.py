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

    def test_opt_in_attempt_binding_rejects_stale_and_missing_job_evidence(self):
        needs = {name: {'result': 'success', 'outputs': {'sha': SHA, 'attempt': '2'}} for name in JOBS}
        env = {**os.environ, 'GITHUB_SHA': SHA, 'GITHUB_RUN_ATTEMPT': '2',
               'RELEASE_BIND_ATTEMPT': 'true'}
        for attempt, expected in [('2', 'passed'), ('1', 'incomplete'), (None, 'incomplete')]:
            with self.subTest(attempt=attempt):
                scenario = json.loads(json.dumps(needs))
                if attempt is None:
                    del scenario['android']['outputs']['attempt']
                else:
                    scenario['android']['outputs']['attempt'] = attempt
                proc = subprocess.run([sys.executable, str(SCRIPT)], text=True, capture_output=True,
                                      env=env | {'RELEASE_NEEDS': json.dumps(scenario)})
                self.assertEqual(1, proc.returncode, proc.stdout + proc.stderr)
                self.assertEqual(expected, json.loads(proc.stdout)['jobs']['android']['status'])

    def test_opt_in_requires_valid_current_attempt(self):
        for attempt in (None, '', '0', '01', 'abc'):
            with self.subTest(attempt=attempt):
                env = {**os.environ, 'GITHUB_SHA': SHA, 'RELEASE_BIND_ATTEMPT': 'true', 'RELEASE_NEEDS': '{}'}
                env.pop('GITHUB_RUN_ATTEMPT', None)
                if attempt is not None:
                    env['GITHUB_RUN_ATTEMPT'] = attempt
                proc = subprocess.run([sys.executable, str(SCRIPT)], text=True, capture_output=True, env=env)
                self.assertEqual(2, proc.returncode, proc.stdout + proc.stderr)
                self.assertEqual('invalid', json.loads(proc.stdout)['status'])

    def test_opt_in_attempt_binding_rejects_malformed_job_attempts(self):
        env = {**os.environ, 'GITHUB_SHA': SHA, 'GITHUB_RUN_ATTEMPT': '2', 'RELEASE_BIND_ATTEMPT': 'true'}
        for attempt in ('0', '01', '-1', 'abc', 2, True, [], {}):
            with self.subTest(attempt=attempt):
                needs = {'android': {'result': 'success', 'outputs': {'sha': SHA, 'attempt': attempt}}}
                proc = subprocess.run([sys.executable, str(SCRIPT)], text=True, capture_output=True,
                                      env=env | {'RELEASE_NEEDS': json.dumps(needs)})
                self.assertEqual(2, proc.returncode, proc.stdout + proc.stderr)
                self.assertEqual('invalid', json.loads(proc.stdout)['status'])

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
