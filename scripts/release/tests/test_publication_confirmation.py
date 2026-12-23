import os
import shutil
from pathlib import Path
import subprocess
import tempfile
import unittest

import yaml

ROOT = Path(__file__).resolve().parents[3]


class PublicationConfirmationTest(unittest.TestCase):
    def setUp(self):
        self.jobs = yaml.load((ROOT / '.github/workflows/release.yml').read_text(), Loader=yaml.BaseLoader)['jobs']
        self.steps = self.jobs['publish']['steps']

    def test_promotion_requires_validation_of_the_staged_deployment(self):
        validate = next(step for step in self.steps if 'central-publisher.py wait-validated ' in step.get('run', ''))
        promote = next(step for step in self.steps if 'central-publisher.py promote ' in step.get('run', ''))
        self.assertLess(self.steps.index(validate), self.steps.index(promote))
        for step in (validate, promote):
            self.assertNotIn('if', step)
            self.assertNotIn('continue-on-error', step)
            self.assertEqual(step['env']['DEPLOYMENT'], '${{ steps.stage.outputs.deployment_id }}')
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            fake = path / 'python3'
            fake.write_text(f'#!{shutil.which("bash")}\nprintf "%s\\n" "$@"\nexit 42\n')
            fake.chmod(0o755)
            env = os.environ | {'PATH': str(path) + ':' + os.environ['PATH'],
                                'VERSION': '0.2.0', 'DEPLOYMENT': 'staged-id',
                                'GITHUB_STEP_SUMMARY': str(path / 'summary')}
            failure = subprocess.run(['bash', '-e', '-o', 'pipefail', '-c', validate['run']],
                                     env=env, capture_output=True, text=True)
            self.assertEqual(failure.returncode, 42, failure.stderr)
            self.assertEqual(failure.stdout.splitlines(),
                             ['scripts/release/central-publisher.py', 'wait-validated', '0.2.0', 'staged-id'])
            self.assertFalse((path / 'summary').exists())

    def test_promotion_and_observation_outcomes(self):
        promote = next(step for step in self.steps if 'central-publisher.py promote ' in step.get('run', ''))
        poll = next(step for step in self.steps if 'central-publisher.py wait-published ' in step.get('run', ''))
        self.assertIsNot(promote, poll, 'promotion acknowledgement and Portal observation must be separate steps')
        self.assertLess(self.steps.index(promote), self.steps.index(poll))
        self.assertNotIn('continue-on-error', promote)
        self.assertNotIn('if', poll)  # GitHub's default success() gate
        self.assertEqual(poll.get('continue-on-error'), 'true')
        warning = next(step for step in self.steps if '::warning::Central promotion was acknowledged' in step.get('run', ''))
        self.assertGreater(self.steps.index(warning), self.steps.index(poll))
        self.assertEqual(warning.get('if'), f"steps.{poll['id']}.outcome == 'failure'")
        self.assertEqual(promote['env']['DEPLOYMENT'], poll['env']['DEPLOYMENT'])
        self.assertEqual(promote['env']['DEPLOYMENT'], '${{ steps.stage.outputs.deployment_id }}')
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            fake = path / 'python3'
            fake.write_text(f'#!{shutil.which("bash")}\nprintf "%s\\n" "$2" >> "$CALLS"\nif [[ $2 == promote ]]; then exit "$PROMOTE_EXIT"; fi\nexit "$POLL_EXIT"\n')
            fake.chmod(0o755)
            for promote_exit, poll_exit, expected in [(1, 0, ['promote']), (0, 1, ['promote', 'wait-published']), (0, 0, ['promote', 'wait-published'])]:
                with self.subTest(promote_exit=promote_exit, poll_exit=poll_exit):
                    calls = path / 'calls'
                    calls.unlink(missing_ok=True)
                    summary = path / 'summary'
                    summary.write_text('')
                    env = os.environ | {'PATH': str(path) + ':' + os.environ['PATH'], 'CALLS': str(calls),
                                        'PROMOTE_EXIT': str(promote_exit), 'POLL_EXIT': str(poll_exit),
                                        'VERSION': '0.1.0', 'DEPLOYMENT': 'deployment', 'GITHUB_STEP_SUMMARY': str(summary)}
                    first = subprocess.run(['bash', '-e', '-o', 'pipefail', '-c', promote['run']], env=env, capture_output=True, text=True)
                    success = first.returncode == 0
                    if success:
                        second = subprocess.run(['bash', '-e', '-o', 'pipefail', '-c', poll['run']], env=env, capture_output=True, text=True)
                        success = second.returncode == 0 or poll.get('continue-on-error') == 'true'
                        if second.returncode != 0:
                            report = subprocess.run(['bash', '-e', '-o', 'pipefail', '-c', warning['run']], env=env, capture_output=True, text=True, check=True)
                            self.assertIn('::warning::', report.stdout)
                    self.assertEqual(success, promote_exit == 0)
                    self.assertEqual(calls.read_text().splitlines(), expected)
                    report = summary.read_text()
                    self.assertEqual('(HTTP 204)' in report, promote_exit == 0)
                    self.assertEqual('could not be confirmed' in report, promote_exit == 0 and poll_exit != 0)
                    self.assertEqual('is PUBLISHED' in report, promote_exit == 0 and poll_exit == 0)

    def test_release_depends_on_exact_public_bytes(self):
        verify = self.jobs['verify-public']
        self.assertIn('publish', verify['needs'])
        self.assertNotIn('if', verify)
        self.assertEqual(verify['env']['SIGNED_ID'], '${{ needs.publish.outputs.artifact_id }}')
        self.assertEqual(verify['env']['SIGNED_SHA'], '${{ needs.publish.outputs.record_sha256 }}')
        text = str(verify)
        self.assertNotIn('secrets.', text)
        self.assertIn('sha256sum --check --strict', text)
        public_check = next(step for step in verify['steps'] if 'central-publisher.py verify-public ' in step.get('run', ''))
        self.assertIn('central-publisher.py verify-public "$VERSION" "$RUNNER_TEMP/signed/central.zip" "$ZIP_SHA"', public_check['run'])
        self.assertNotIn('if', public_check)
        self.assertNotIn('continue-on-error', public_check)
        self.assertNotIn('continue-on-error', verify)
        self.assertIn('verify-public', self.jobs['github-release']['needs'])
        self.assertEqual(self.jobs['github-release']['if'], 'github.run_attempt == 1')


if __name__ == '__main__':
    unittest.main()
