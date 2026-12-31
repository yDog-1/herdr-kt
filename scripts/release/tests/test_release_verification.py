import json
import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[3]
WORKFLOW = ROOT / '.github/workflows/release-verification.yml'
PROOF = {'build', 'jvm_core', 'ssh_e2e', 'distribution', 'android'}


def read_yaml(path):
    return yaml.load(path.read_text(), Loader=yaml.BaseLoader)


def step(job, name):
    return next(item for item in job['steps'] if item.get('name') == name)


class ReleaseVerificationTest(unittest.TestCase):
    def setUp(self):
        self.workflow = read_yaml(WORKFLOW)
        self.jobs = self.workflow['jobs']

    def test_manual_job_names_are_distinct_from_ci_and_rehearsal(self):
        workflows = ROOT / '.github/workflows'
        others = (read_yaml(workflows / name)['jobs'] for name in ('ci.yml', 'hosted-release-rehearsal.yml'))
        names = [job.get('name', job_id) for job_id, job in self.jobs.items()]
        other_names = {job.get('name', job_id) for jobs in others for job_id, job in jobs.items()}
        self.assertTrue(all('name' in job for job in self.jobs.values()))
        self.assertEqual(len(names), len(set(names)))
        self.assertFalse(set(names) & other_names)

    def test_manual_read_only_workflow_gates_all_proof_jobs_on_candidate(self):
        self.assertEqual(set(self.workflow['on']), {'workflow_dispatch'})
        inputs = self.workflow['on']['workflow_dispatch']['inputs']
        self.assertEqual(set(inputs), {'expected_sha'})
        self.assertEqual((inputs['expected_sha']['type'], inputs['expected_sha']['required']), ('string', 'true'))
        self.assertEqual(self.workflow['permissions'], {'contents': 'read'})
        self.assertEqual(self.workflow['env']['EXPECTED_SHA'], '${{ inputs.expected_sha }}')
        self.assertEqual(set(self.jobs), PROOF | {'candidate', 'report'})
        self.assertEqual(set(self.jobs['report']['needs']), PROOF | {'candidate'})
        self.assertEqual(self.jobs['report']['if'], 'always() && !cancelled()')
        for name, job in self.jobs.items():
            with self.subTest(job=name):
                checkout = job['steps'][0]
                self.assertTrue(checkout['uses'].startswith('actions/checkout@'))
                ref = 'needs.candidate.outputs.sha' if name in PROOF else 'github.sha'
                self.assertEqual(checkout['with'], {'ref': '${{ ' + ref + ' }}', 'persist-credentials': 'false'})
                self.assertNotIn('continue-on-error', job)
                self.assertNotIn('environment', job)
                if name != 'report':
                    self.assertEqual(job['outputs']['sha'], '${{ steps.revision.outputs.sha }}')
                    self.assertEqual(job['outputs']['attempt'], '${{ steps.revision.outputs.attempt }}')
                    self.assertEqual(job['steps'][1]['id'], 'revision')
                    self.assertNotIn('if', job['steps'][1])
                if name in PROOF:
                    self.assertEqual(job['needs'], 'candidate')
                    self.assertEqual(job['if'], "needs.candidate.outputs.sha != '' && needs.candidate.outputs.sha == inputs.expected_sha")
                    self.assertFalse(any('continue-on-error' in item for item in job['steps']))

    def test_revision_step_checks_dispatch_input_event_and_checkout(self):
        head = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
        other = f'{int(head, 16) ^ 1:040x}'
        cases = [(head, head, True), ('', head, False), (head[:8], head, False),
                 (head + '; echo unexpected', head, False), (other, head, False),
                 (other, other, False), (head, '', False)]
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / 'output'
            for name in PROOF | {'candidate'}:
                revision = self.jobs[name]['steps'][1]['run']
                for expected, event, allowed in cases:
                    with self.subTest(job=name, expected=expected, event=event):
                        output.write_text('')
                        result = subprocess.run(['bash', '-e', '-c', revision], cwd=ROOT, capture_output=True,
                                                env={**os.environ, 'EXPECTED_SHA': expected, 'GITHUB_SHA': event,
                                                     'GITHUB_RUN_ATTEMPT': '2', 'GITHUB_OUTPUT': str(output)})
                        self.assertEqual(result.returncode == 0, allowed, result.stderr.decode())
                        self.assertEqual(output.read_text(), f'sha={head}\nattempt=2\n' if allowed else '')

    def test_report_step_keeps_invalid_and_incomplete_distinct(self):
        report = step(self.jobs['report'], 'Summarize candidate evidence')
        self.assertEqual(report['env']['RELEASE_NEEDS'], '${{ toJSON(needs) }}')
        self.assertEqual(report['env']['RELEASE_BIND_ATTEMPT'], 'true')
        head = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
        needs = {name: {'result': 'success', 'outputs': {'sha': head, 'attempt': '2'}} for name in PROOF | {'candidate'}}
        cases = [(head, head, needs, 1), (head, head, {}, 1), ('', head, needs, 2),
                 ('f' * 40, head, needs, 2), ('f' * 40, 'f' * 40, needs, 2),
                 (head, head, {**needs, 'jvm_core': {'result': 'skipped'}}, 1),
                 (head, head, {**needs, 'jvm_core': {**needs['jvm_core'], 'result': 'failure'}}, 1),
                 (head, head, {**needs, 'jvm_core': {'result': 'success'}}, 1),
                 (head, head, {**needs, 'jvm_core': {'result': 'success',
                                                   'outputs': {'sha': 'f' * 40, 'attempt': '2'}}}, 1),
                 (head, head, {**needs, 'jvm_core': {'result': 'success', 'outputs': {'sha': head, 'attempt': '1'}}}, 1),
                 (head, head, {**needs, 'jvm_core': {'result': 'success', 'outputs': {'sha': head}}}, 1),
                 (head, head, {'build': None}, 2)]
        with tempfile.TemporaryDirectory() as directory:
            temp = Path(directory)
            for expected, event, data, code in cases:
                with self.subTest(expected=expected, event=event, data=data):
                    result = subprocess.run(['bash', '-e', '-c', report['run']], cwd=ROOT, text=True,
                                            capture_output=True, env={**os.environ, 'EXPECTED_SHA': expected,
                                                'GITHUB_SHA': event, 'GITHUB_RUN_ATTEMPT': '2',
                                                'RELEASE_BIND_ATTEMPT': 'true', 'RELEASE_NEEDS': json.dumps(data),
                                                'RUNNER_TEMP': directory, 'GITHUB_STEP_SUMMARY': str(temp / 'summary')})
                    self.assertEqual(code, result.returncode, result.stdout + result.stderr)
                    evidence = json.loads((temp / 'release-report.json').read_text())
                    self.assertEqual('incomplete' if code == 1 else 'invalid', evidence['status'])
                    if data == needs and expected == event == head:
                        self.assertTrue(all(job['status'] == 'passed' for job in evidence['jobs'].values()))
                        self.assertTrue(evidence['blockers'])
                    elif code == 1:
                        self.assertEqual('incomplete', evidence['jobs']['jvm_core']['status'])
            missing = subprocess.run(['bash', '-e', '-c', report['run']], cwd=temp, capture_output=True,
                                     env={**os.environ, 'EXPECTED_SHA': head, 'GITHUB_SHA': head,
                                          'RELEASE_NEEDS': json.dumps(needs), 'RUNNER_TEMP': directory,
                                          'GITHUB_STEP_SUMMARY': str(temp / 'summary')})
            self.assertEqual(1, missing.returncode, missing.stderr.decode())
            evidence = json.loads((temp / 'release-report.json').read_text())
            self.assertEqual({'status': 'incomplete', 'error': 'report checkout unavailable'}, evidence)

    def test_jvm_core_gates_and_evidence_are_required(self):
        job = self.jobs['jvm_core']
        gate = step(job, 'Run and gate fresh pinned Core tests')
        self.assertEqual(gate['run'].splitlines(), [
            'rm -rf build/test-results/jvmCoreTest build/release-conformance',
            'python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon --rerun-tasks',
            'python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest',
        ])
        aggregate = step(job, 'Generate conformance evidence')
        self.assertIn('python3 scripts/release/conformance_reports.py', aggregate['run'])
        self.assertEqual(aggregate['if'], "always() && !cancelled() && steps.revision.outcome == 'success'")
        artifact = step(job, 'Retain conformance evidence')
        self.assertEqual(artifact['if'], aggregate['if'])
        self.assertEqual(artifact['with']['if-no-files-found'], 'error')
        self.assertIn('build/release-conformance/*.json', artifact['with']['path'])
        self.assertIn('build/test-results/jvmCoreTest/TEST-*.xml', artifact['with']['path'])

    def test_conformance_step_preserves_report_status_and_exit_code(self):
        aggregate = step(self.jobs['jvm_core'], 'Generate conformance evidence')
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            stub = root / 'scripts/release/conformance_reports.py'
            stub.parent.mkdir(parents=True)
            for code, status in enumerate(('passed', 'incomplete', 'invalid')):
                with self.subTest(status=status):
                    summary = root / 'step-summary'
                    summary.write_text('')
                    payload = json.dumps({'status': status})
                    stub.write_text(f'print({payload!r})\nraise SystemExit({code})\n')
                    result = subprocess.run(['bash', '-e', '-c', aggregate['run']], cwd=root, capture_output=True,
                                            env={**os.environ, 'RUNNER_TEMP': directory,
                                                 'GITHUB_STEP_SUMMARY': str(summary)})
                    self.assertEqual(code, result.returncode, result.stderr.decode())
                    self.assertIn(payload, summary.read_text())

    def test_android_and_license_audit_match_current_upstream_pins(self):
        pins = read_yaml(ROOT / 'upstream.lock')
        android = (ROOT / 'scripts/android-device-e2e.sh').read_text()
        binary = pins['core']['binary']
        self.assertEqual(re.findall(r'^  curl --max-time 45 -fsSL (https://\S+) -o "\$root/core\.tar\.gz"$', android, re.M),
                         [binary['official_linux_x86_64_asset']])
        self.assertEqual(re.findall(r'^  printf .*? ([0-9a-f]{64}) "\$root/core\.tar\.gz" \| sha256sum -c -$', android, re.M),
                         [binary['official_linux_x86_64_sha256']])
        license_audit = (ROOT / 'scripts/upstream/verify-license-audit.sh').read_text()
        for var, pin in [('core_sha', 'core'), ('app_sha', 'herdr_app')]:
            self.assertEqual(re.findall(rf'^{var}=([0-9a-f]{{40}})$', license_audit, re.M), [pins[pin]['commit']])
