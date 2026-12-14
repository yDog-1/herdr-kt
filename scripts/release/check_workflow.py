#!/usr/bin/env python3
"""Exercise release workflow controls without contacting GitHub or running CI jobs."""
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / '.github/workflows/release-verification.yml'


def android_archive_pin(script):
    url, = re.findall(r'^curl --max-time 45 -fsSL (https://\S+) -o "\$root/core\.tar\.gz"$', script, re.M)
    checksum, = re.findall(r"^printf '%s  %s\\n' ([0-9a-f]{64}) \"\$root/core\.tar\.gz\" \| sha256sum -c -$", script, re.M)
    return url, checksum


class WorkflowControlsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.workflow = yaml.load(WORKFLOW.read_text(), Loader=yaml.BaseLoader)
        cls.jobs = cls.workflow['jobs']
        cls.pins = yaml.load((ROOT / 'upstream.lock').read_text(), Loader=yaml.BaseLoader)

    def test_only_dedicated_branch_pushes_and_manual_dispatch(self):
        triggers = self.workflow['on']
        self.assertEqual(set(triggers), {'push', 'workflow_dispatch'})
        self.assertEqual(triggers['push'], {'branches': ['release-check/**']})
        expected_sha = triggers['workflow_dispatch']['inputs']['expected_sha']
        self.assertEqual((expected_sha['type'], expected_sha['required']), ('string', 'true'))

    def test_fork_push_or_deletion_cannot_start_any_job(self):
        self.assertEqual(
            self.jobs['candidate'].get('if'),
            "github.event_name != 'push' || (github.repository == 'yDog-1/herdr-kt' && !github.event.deleted)",
        )
        proof_jobs = {'build', 'jvm_core', 'ssh_e2e', 'distribution', 'android', 'upstream'}
        self.assertEqual(set(self.jobs), proof_jobs | {'candidate', 'security_matrix', 'conformance', 'report'})
        for job in proof_jobs:
            self.assertEqual(self.jobs[job]['needs'], 'candidate')
            self.assertNotIn('if', self.jobs[job])
        self.assertEqual(self.jobs['report']['if'], "always() && needs.candidate.result != 'skipped'")
        self.assertEqual(set(self.jobs['security_matrix']['needs']), {'candidate', 'build', 'jvm_core', 'ssh_e2e', 'android'})
        self.assertEqual(set(self.jobs['conformance']['needs']), {'candidate', 'build', 'jvm_core'})
        self.assertEqual(set(self.jobs['report']['needs']), proof_jobs | {'candidate', 'security_matrix', 'conformance'})

    def test_security_matrix_consumes_same_run_reports(self):
        for job, artifact in [('build', 'unit-test-evidence'), ('jvm_core', 'core-test-evidence')]:
            self.assertTrue(any(step.get('with', {}).get('name') == artifact and step.get('uses', '').startswith('actions/upload-artifact@') for step in self.jobs[job]['steps']))
        steps = self.jobs['security_matrix']['steps']
        downloads = [step for step in steps if step.get('uses', '').startswith('actions/download-artifact@')]
        self.assertEqual({step['with']['name'] for step in downloads}, {'unit-test-evidence', 'core-test-evidence'})
        self.assertTrue(all('run-id' not in step['with'] for step in downloads))
        self.assertIn('scripts/release/security_matrix_gate.py', '\n'.join(step.get('run', '') for step in steps))
        steps = self.jobs['conformance']['steps']
        downloads = [step for step in steps if step.get('uses', '').startswith('actions/download-artifact@')]
        self.assertEqual({step['with']['name'] for step in downloads}, {'unit-test-evidence', 'core-test-evidence'})
        self.assertTrue(all('run-id' not in step['with'] for step in downloads))
        commands = '\n'.join(step.get('run', '') for step in steps)
        self.assertIn('--core-results evidence/core --unit-results evidence/unit', commands)
        self.assertIn('pyyaml==6.0.4 jsonschema==4.26.0', commands)
        self.assertIn('.venv/bin/python scripts/release/conformance_reports.py', commands)
        self.assertIn('exit "$result"', commands)

    def test_conformance_upload_includes_json_and_markdown(self):
        upload, = (step for step in self.jobs['conformance']['steps']
                   if step.get('with', {}).get('name') == 'conformance-evidence')
        self.assertEqual(set(upload['with']['path'].splitlines()),
                         {'build/release-conformance/*.json', 'build/release-conformance/*.md'})
        self.assertEqual(upload['with']['if-no-files-found'], 'error')

    def test_unit_xml_upload_requires_successful_credential_guard(self):
        steps = self.jobs['build']['steps']
        guard, = (step for step in steps if step.get('id') == 'credential_guard')
        upload, = (step for step in steps if step.get('with', {}).get('name') == 'unit-test-evidence')
        self.assertLess(steps.index(guard), steps.index(upload))
        self.assertEqual(guard['if'], "always() && steps.revision.outcome == 'success'")
        self.assertEqual(guard['run'].splitlines(), [
            'python3 scripts/release/credential_xml_guard.py build/test-results/jvmTest',
            'python3 scripts/release/artifact_credential_guard.py build/test-results/jvmTest/*.xml',
        ])
        self.assertEqual(upload['if'], "always() && steps.revision.outcome == 'success' && steps.credential_guard.outcome == 'success'")
        self.assertEqual(upload['with']['path'], 'build/test-results/jvmTest/*.xml')

    def test_each_other_artifact_requires_a_successful_scan(self):
        for job, name, guard_id, path in (
            ('jvm_core', 'core-test-evidence', 'core_guard', 'build/test-results/jvmCoreTest/*.xml'),
            ('conformance', 'conformance-evidence', 'conformance_guard', 'build/release-conformance/*.json build/release-conformance/*.md'),
            ('android', 'android-instrumentation-evidence', 'android_guard', 'build/android-instrumentation/result.txt'),
            ('report', 'release-evidence', 'release_guard', 'release-report.json'),
        ):
            with self.subTest(job=job):
                steps = self.jobs[job]['steps']
                guard, = (step for step in steps if step.get('id') == guard_id)
                upload, = (step for step in steps if step.get('with', {}).get('name') == name)
                self.assertLess(steps.index(guard), steps.index(upload))
                self.assertIn('python3 scripts/release/artifact_credential_guard.py ' + path, guard['run'])
                self.assertIn('steps.' + guard_id + ".outcome == 'success'", upload['if'])
                self.assertEqual(upload['with']['if-no-files-found'], 'error')

    def test_build_validates_templates_fixtures_before_gradle(self):
        step, = (step for step in self.jobs['build']['steps'] if 'python3 -m venv .venv' in step.get('run', ''))
        commands = step['run'].splitlines()
        install = '.venv/bin/pip install --disable-pip-version-check pyyaml==6.0.4 jsonschema==4.26.0'
        validate = '.venv/bin/python scripts/validate_templates_contract.py'
        gradle = './gradlew check -PrpcPython=.venv/bin/python --no-daemon --rerun-tasks'
        self.assertLess(commands.index(install), commands.index(validate))
        self.assertLess(commands.index(validate), commands.index(gradle))
        self.assertIn(".venv/bin/python -m unittest discover -s scripts/conformance -p 'test_*.py'", commands)

    def test_upstream_checks_pinned_release_with_its_own_python_environment(self):
        job = self.jobs['upstream']
        commands = '\n'.join(step.get('run', '') for step in job['steps'])
        self.assertIn('pyyaml==6.0.4', commands)
        self.assertIn('.venv/bin/python scripts/upstream/verify_release.py', commands)
        self.assertEqual(job['outputs']['sha'], '${{ steps.revision.outputs.sha }}')

    def test_each_checkout_uses_the_immutable_event_sha(self):
        self.assertEqual(self.workflow['permissions'], {'contents': 'read'})
        for name, job in self.jobs.items():
            with self.subTest(job=name):
                checkout, = (step for step in job['steps'] if step.get('uses', '').startswith('actions/checkout@'))
                self.assertEqual(checkout['with'], {'ref': '${{ github.sha }}', 'persist-credentials': 'false'})

    def test_candidate_checks_event_sha_dispatch_input_and_real_checkout(self):
        step, = (step for step in self.jobs['candidate']['steps'] if step.get('id') == 'revision')
        self.assertEqual(step['env'], {'EXPECTED_SHA': '${{ inputs.expected_sha }}'})
        head = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
        other = f'{int(head, 16) ^ 1:040x}'
        cases = [
            ('push', '', head, True),
            ('push', other, head, True),
            ('push', '', other, False),
            ('workflow_dispatch', head, head, True),
            ('workflow_dispatch', head[:7], head, False),
            ('workflow_dispatch', '', head, False),
            ('workflow_dispatch', other, head, False),
            ('workflow_dispatch', other, other, False),
        ]
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / 'github-output'
            for event, expected, event_sha, allowed in cases:
                with self.subTest(event=event, expected=expected, event_sha=event_sha):
                    output.write_text('')
                    env = dict(os.environ, GITHUB_EVENT_NAME=event, EXPECTED_SHA=expected,
                               GITHUB_SHA=event_sha, GITHUB_OUTPUT=str(output))
                    result = subprocess.run(['bash', '-e', '-c', step['run']], cwd=ROOT, env=env, capture_output=True)
                    self.assertEqual(result.returncode == 0, allowed, result.stderr.decode())
                    self.assertEqual(output.read_text(), f'sha={head}\n' if allowed else '')

    def test_android_sdk_preflight_uses_hosted_sdk_not_path(self):
        step, = (step for step in self.jobs['android']['steps'] if step.get('name') == 'Require KVM and Android SDK 36')
        bash = shutil.which('bash')
        host_checks = '''
        test() {
            case "$2" in /dev/kvm|/usr/sbin/sshd) return 0;; esac
            builtin test "$@"
        }
        sudo() { [[ "$*" == 'chmod a+rw /dev/kvm' ]]; }
        '''
        cases = [
            ('sdkmanager outside PATH', True, True, False, ''),
            ('unrelated sdkmanager on PATH', True, True, True, ''),
            ('hosted sdkmanager missing', False, True, True, 'sdkmanager unavailable'),
            ('hosted licenses missing', True, False, False, 'SDK licenses unavailable'),
        ]
        for name, has_manager, has_licenses, has_decoy, error in cases:
            with self.subTest(name=name), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                sdk = root / 'hosted sdk'
                tools = sdk / 'cmdline-tools/latest/bin'
                path = root / 'bin'
                path.mkdir()
                if has_licenses:
                    (sdk / 'licenses').mkdir(parents=True)
                if has_manager:
                    tools.mkdir(parents=True)
                    manager = tools / 'sdkmanager'
                    manager.write_text(f'#!{bash}\nprintf \'%s\\n\' "$@" > "$SDK_CALL"\n! IFS= read -r answer\n')
                    manager.chmod(0o700)
                if has_decoy:
                    decoy = path / 'sdkmanager'
                    decoy.write_text(f'#!{bash}\necho unexpected sdkmanager > "$SDK_CALL"\nexit 1\n')
                    decoy.chmod(0o700)
                call, github_path = root / 'sdk-call', root / 'github-path'
                env = {'PATH': str(path), 'ANDROID_HOME': str(sdk), 'GITHUB_PATH': str(github_path), 'SDK_CALL': str(call)}
                result = subprocess.run([bash, '-e', '-c', host_checks + step['run']], env=env, cwd=root,
                                        input='unexpected license answer\n', capture_output=True, text=True, timeout=5)
                if error:
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(error, result.stderr)
                    self.assertFalse(call.exists())
                    self.assertFalse(github_path.exists())
                else:
                    self.assertEqual(result.returncode, 0, result.stderr)
                    self.assertEqual(call.read_text().splitlines(), [f'--sdk_root={sdk}', 'platforms;android-36',
                                                                     'build-tools;36.0.0', 'system-images;android-36;default;x86_64'])
                    self.assertEqual(set(github_path.read_text().splitlines()),
                                     {str(sdk / 'emulator'), str(sdk / 'platform-tools'), str(tools), '/usr/sbin'})

    def test_android_archive_matches_upstream_lock(self):
        pin = self.pins['core']['binary']
        script = (ROOT / 'scripts/android-device-e2e.sh').read_text()
        self.assertEqual(
            android_archive_pin(script),
            (pin['official_linux_x86_64_asset'], pin['official_linux_x86_64_sha256']),
            'Android SSH must download the same Core archive pinned in upstream.lock',
        )

    def test_license_audit_revisions_match_upstream_lock(self):
        script = (ROOT / 'scripts/upstream/verify-license-audit.sh').read_text()
        for name, section in [('core_sha', 'core'), ('app_sha', 'herdr_app')]:
            with self.subTest(section=section):
                self.assertEqual(
                    re.findall(rf'^{name}=([0-9a-f]{{40}})$', script, re.M),
                    [self.pins[section]['commit']],
                    'The license audit must check the same revisions pinned in upstream.lock',
                )


if __name__ == '__main__':
    unittest.main()
