import os
from pathlib import Path
import subprocess
import unittest

import yaml

WORKFLOWS = Path(__file__).resolve().parents[3] / '.github/workflows'


def workflow(name):
    return yaml.load((WORKFLOWS / f'{name}.yml').read_text(), Loader=yaml.BaseLoader)


class AndroidWorkflowsTest(unittest.TestCase):
    def test_android_ssh_runs_on_every_pull_request(self):
        ci = workflow('ci')
        self.assertEqual(ci['on']['pull_request'], '')
        self.assertEqual(ci['on']['push']['branches'], ['main'])
        job = ci['jobs'].get('android-ssh')
        self.assertIsNotNone(job, 'CI is missing the Android SSH device job')
        self.assertNotIn('if', job)
        self.assertNotIn('continue-on-error', job)
        self.assertTrue(any('bash scripts/android-device-e2e.sh' in step.get('run', '')
                            for step in job['steps']))

    def test_rehearsal_rejects_wrong_sha_or_unprotected_ref(self):
        rehearsal = workflow('release-candidate')
        inputs = rehearsal['on']['workflow_dispatch']['inputs']
        self.assertIn('expected_sha', inputs, 'rehearsal does not require the intended SHA')
        self.assertEqual(inputs['expected_sha']['required'], 'true')
        self.assertEqual(rehearsal['jobs']['ci']['needs'], 'gate')
        gate = rehearsal['jobs']['gate']['steps'][0]
        self.assertEqual(gate['env']['EXPECTED_SHA'], '${{ inputs.expected_sha }}')
        sha = 'a' * 40
        event = {
            'EXPECTED_SHA': sha, 'GITHUB_SHA': sha,
            'GITHUB_REF': 'refs/heads/main', 'GITHUB_REF_PROTECTED': 'true',
        }
        for overrides, success in (
            ({}, True),
            ({'EXPECTED_SHA': 'b' * 40}, False),
            ({'EXPECTED_SHA': ''}, False),
            ({'GITHUB_REF': 'refs/heads/work'}, False),
            ({'GITHUB_REF_PROTECTED': 'false'}, False),
        ):
            with self.subTest(overrides=overrides):
                result = subprocess.run(['bash', '-euc', gate['run']],
                                        env=os.environ | event | overrides,
                                        capture_output=True, text=True, timeout=5)
                self.assertEqual(result.returncode == 0, success, result.stderr)

    def test_release_still_requires_same_packaged_candidate_check(self):
        release = workflow('release')['jobs']
        rehearsal = workflow('release-candidate')['jobs']
        self.assertEqual(rehearsal['candidate']['uses'], './.github/workflows/build-release-candidate.yml')
        self.assertEqual(rehearsal['candidate']['needs'], 'ci')
        self.assertEqual(release['candidate']['uses'], rehearsal['candidate']['uses'])
        self.assertIn('candidate', release['publish']['needs'])
        self.assertNotIn('publish', rehearsal)


if __name__ == '__main__':
    unittest.main()
