import json
import os
import shutil
import subprocess
from pathlib import Path
import tempfile
import unittest

import yaml

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / 'scripts/release/verify_rehearsal_candidate.py'
WORKFLOW = ROOT / '.github/workflows/hosted-release-rehearsal.yml'
REPOSITORY = 'yDog-1/herdr-kt'
BRANCH = 'rehearsal/issue-260'
REF = f'refs/heads/{BRANCH}'


class HostedReleaseRehearsalTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        path = Path(directory.name)
        self.checkout = path / 'checkout'
        self.checkout.mkdir()
        self.git('init', '-q', '--object-format=sha1', '-b', BRANCH)
        self.git('commit', '--allow-empty', '-qm', 'previous candidate')
        self.previous_sha = self.git('rev-parse', 'HEAD')
        scripts = self.checkout / 'scripts/release'
        scripts.mkdir(parents=True)
        shutil.copy(SCRIPT, scripts)
        shutil.copy(SCRIPT.with_name('stable_report.py'), scripts)
        self.git('add', '.')
        self.git('commit', '-qm', 'pushed candidate')
        self.sha = self.git('rev-parse', REF)
        self.git('checkout', '-q', '--detach', self.sha)
        self.event_path = path / 'event.json'
        self.event = {
            'ref': REF,
            'after': self.sha,
            'forced': False,
            'deleted': False,
            'repository': {'full_name': REPOSITORY},
        }
        self.env = os.environ | {
            'GITHUB_REPOSITORY': REPOSITORY,
            'GITHUB_EVENT_NAME': 'push',
            'GITHUB_REF': REF,
            'GITHUB_SHA': self.sha,
            'GITHUB_WORKFLOW_SHA': self.sha,
            'GITHUB_EVENT_PATH': str(self.event_path),
        }

    def git(self, *args):
        return subprocess.check_output(
            ['git', '-c', 'user.name=Test', '-c', 'user.email=test@example.org',
             '-c', 'commit.gpgsign=false', '-c', 'core.hooksPath=/dev/null', *args],
            cwd=self.checkout, text=True, timeout=5,
        ).strip()

    def verify(self, *, env=None, payload=None):
        self.event_path.write_text(json.dumps(self.event) if payload is None else payload,
                                   encoding='utf-8')
        return subprocess.run(
            ['python3', str(SCRIPT)], cwd=self.checkout,
            env=self.env if env is None else env,
            capture_output=True, text=True, timeout=5,
        )

    def assert_rejected(self, result):
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertNotRegex(result.stdout, r'(?m)^\s*sha=')

    def report(self, needs, **env):
        workflow = yaml.load(WORKFLOW.read_text(encoding='utf-8'), Loader=yaml.BaseLoader)
        step = next(step for step in workflow['jobs']['report']['steps']
                    if 'RELEASE_NEEDS' in step.get('env', {}))
        self.event_path.write_text(json.dumps(self.event), encoding='utf-8')
        result = subprocess.run(
            ['bash', '-ec', step['run']], cwd=self.checkout,
            env=self.env | {
                'RELEASE_NEEDS': json.dumps(needs),
                'RUNNER_TEMP': str(self.event_path.parent),
                'GITHUB_STEP_SUMMARY': str(self.event_path.with_name('summary.md')),
            } | env,
            capture_output=True, text=True, timeout=5,
        )
        return result, json.loads(self.event_path.with_name('release-report.json').read_text())

    def test_report_cannot_pass_missing_wrong_failed_or_skipped_evidence(self):
        success = {'result': 'success', 'outputs': {'sha': self.sha}}
        needs = dict.fromkeys(('candidate', 'build', 'jvm_core', 'ssh_e2e', 'distribution', 'android'), success)
        for job, expected in (
            (success, 'passed'),
            (None, 'incomplete'),
            ({'result': 'success', 'outputs': {'sha': self.previous_sha}}, 'incomplete'),
            ({'result': 'success', 'outputs': {}}, 'incomplete'),
            (success | {'result': 'failure'}, 'incomplete'),
            (success | {'result': 'skipped'}, 'incomplete'),
        ):
            with self.subTest(job=job):
                scenario = needs | {'android': job}
                if job is None:
                    del scenario['android']
                result, report = self.report(scenario)
                self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
                self.assertEqual(report['sha'], self.sha)
                self.assertEqual(report['status'], 'incomplete')
                self.assertEqual(report['jobs']['android']['status'], expected)

    def test_report_rejects_unverified_candidate(self):
        result, report = self.report({}, GITHUB_SHA=self.previous_sha)
        self.assertEqual(result.returncode, 2, result.stdout + result.stderr)
        self.assertEqual(report['status'], 'invalid')
        self.assertNotIn('sha', report)

    def test_rehearsal_checks_cannot_shadow_ordinary_ci(self):
        def check_names(path):
            workflow = yaml.load(path.read_text(encoding='utf-8'), Loader=yaml.BaseLoader)
            return {job.get('name', job_id) for job_id, job in workflow['jobs'].items()}

        self.assertEqual(check_names(WORKFLOW) & check_names(WORKFLOW.with_name('ci.yml')), set())

    def test_prints_the_verified_push_sha(self):
        result = self.verify()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(result.stdout, f'sha={self.sha}\n')

    def test_rejects_each_missing_environment_value(self):
        for name in ('GITHUB_REPOSITORY', 'GITHUB_EVENT_NAME', 'GITHUB_REF',
                     'GITHUB_SHA', 'GITHUB_WORKFLOW_SHA', 'GITHUB_EVENT_PATH'):
            with self.subTest(name=name):
                env = self.env.copy()
                del env[name]
                self.assert_rejected(self.verify(env=env))

    def test_rejects_bad_environment_evidence(self):
        cases = (
            ('GITHUB_REPOSITORY', 'fork/herdr-kt'),
            ('GITHUB_EVENT_NAME', 'workflow_dispatch'),
            ('GITHUB_REF', 'refs/heads/main'),
            ('GITHUB_SHA', self.previous_sha),
            ('GITHUB_WORKFLOW_SHA', self.previous_sha),
            ('GITHUB_SHA', 'A' * 40),
            ('GITHUB_WORKFLOW_SHA', 'a' * 39),
            ('GITHUB_EVENT_PATH', str(self.event_path.with_name('absent.json'))),
        )
        for name, value in cases:
            with self.subTest(name=name, value=value):
                self.assert_rejected(self.verify(env=self.env | {name: value}))

    def test_rejects_each_missing_push_field(self):
        for name in self.event:
            with self.subTest(name=name):
                event = self.event.copy()
                del event[name]
                self.assert_rejected(self.verify(payload=json.dumps(event)))

    def test_rejects_bad_push_payloads(self):
        cases = (
            ('wrong ref', {'ref': 'refs/heads/main'}),
            ('wrong commit', {'after': self.previous_sha}),
            ('force push', {'forced': True}),
            ('branch deletion', {'deleted': True}),
            ('non-boolean forced flag', {'forced': 0}),
            ('non-boolean deleted flag', {'deleted': 0}),
            ('missing repository name', {'repository': {}}),
            ('wrong repository', {'repository': {'full_name': 'fork/herdr-kt'}}),
        )
        for name, fields in cases:
            with self.subTest(name=name):
                self.assert_rejected(self.verify(payload=json.dumps(self.event | fields)))
        for payload in ('{', '[]'):
            with self.subTest(payload=payload):
                self.assert_rejected(self.verify(payload=payload))

    def test_rejects_other_branches_and_forks_even_when_push_evidence_agrees(self):
        other_ref = 'refs/heads/rehearsal/issue-261'
        self.git('branch', 'rehearsal/issue-261', self.sha)
        for env, fields in (
            ({'GITHUB_REF': other_ref}, {'ref': other_ref}),
            ({'GITHUB_REPOSITORY': 'fork/herdr-kt'},
             {'repository': {'full_name': 'fork/herdr-kt'}}),
        ):
            with self.subTest(env=env):
                self.assert_rejected(self.verify(env=self.env | env,
                                                 payload=json.dumps(self.event | fields)))

    def test_rejects_the_wrong_checkout_even_when_push_evidence_agrees(self):
        self.git('checkout', '-q', '--detach', self.previous_sha)
        self.assert_rejected(self.verify())


if __name__ == '__main__':
    unittest.main()
