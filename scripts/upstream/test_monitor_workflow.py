import base64
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / '.github/workflows/upstream-detection.yml'


class MonitorWorkflowTest(unittest.TestCase):
    def run_detection(self, status, report, ref='refs/heads/main', repo='yDog-1/herdr-kt'):
        workflow = WORKFLOW.read_text()
        block = workflow.split('      - name: Detect upstream changes\n', 1)[1]
        block = block.split('        run: |\n', 1)[1].split('\n\n  notify:', 1)[0]
        script = '\n'.join(line[10:] for line in block.splitlines()) + '\n'
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / '.venv/bin').mkdir(parents=True)
            (root / 'scripts/upstream').mkdir(parents=True)
            shutil.copy(ROOT / 'scripts/upstream/notify.py', root / 'scripts/upstream/notify.py')
            python = root / '.venv/bin/python'
            python.write_text('#!/bin/sh\nif [ "$1" = scripts/upstream/detect.py ]; then printf "%s" "$FIXTURE"; exit "$CODE"; fi\nexec python3 "$@"\n')
            python.chmod(0o755)
            output, summary = root / 'output', root / 'summary'
            output.touch()
            summary.touch()
            env = dict(os.environ, CODE=str(status), FIXTURE=report, ACTUAL_REF=ref,
                       DEFAULT_BRANCH='main', ACTUAL_REPOSITORY=repo,
                       GITHUB_OUTPUT=str(output), GITHUB_STEP_SUMMARY=str(summary))
            result = subprocess.run(['bash', '-e', '-o', 'pipefail', '-c', script], cwd=root,
                                    env=env, capture_output=True, text=True)
            return result, output.read_text()

    def report(self, status):
        sha = 'a' * 40
        return json.dumps({'status': status, 'core': {
            'pin': {'sha': sha, 'tag': 'v1.0.0'}, 'head': {'sha': 'b' * 40 if status == 'changed' else sha},
            'stable': {'sha': sha, 'tag': 'v1.0.0'},
            'head_delta': {'status': status}, 'stable_delta': {'status': 'unchanged'},
            'untrusted': '::error::must not cross the boundary'}})

    def test_valid_change_transfers_only_projection(self):
        result, output = self.run_detection(1, self.report('changed'))
        self.assertEqual(result.returncode, 0, result.stderr)
        values = dict(line.split('=', 1) for line in output.splitlines())
        self.assertEqual(values['eligible'], 'true')
        projected = json.loads(base64.b64decode(values['report']))
        self.assertNotIn('untrusted', projected['core'])
        self.assertNotIn('::error::must not cross', result.stdout + result.stderr + output)
        self.assertIn(base64.b64encode(self.report('changed').encode()).decode(), result.stdout)

    def test_ref_comparison_is_case_sensitive(self):
        result, output = self.run_detection(1, self.report('changed'), 'refs/heads/Main')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(output, '')

    def test_noncanonical_repository_is_not_eligible(self):
        for repo in ('other/herdr-kt', 'ydog-1/herdr-kt'):
            with self.subTest(repo=repo):
                result, output = self.run_detection(1, self.report('changed'), repo=repo)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(output, '')

    def test_invalid_encoding_never_invokes_notification(self):
        workflow = WORKFLOW.read_text()
        block = workflow.split('      - name: Notify about Core changes\n', 1)[1].split('        run: |\n', 1)[1]
        script = '\n'.join(line[10:] for line in block.splitlines()) + '\n'
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            bin_dir = root / 'bin'
            bin_dir.mkdir()
            python = bin_dir / 'python3'
            python.write_text('#!/bin/sh\nprintf invoked > "$CALLED"\n')
            python.chmod(0o755)
            called = root / 'called'
            env = dict(os.environ, PATH=str(bin_dir) + os.pathsep + os.environ['PATH'],
                       REPORT='e30=!', GH_REPO='yDog-1/herdr-kt', CALLED=str(called))
            result = subprocess.run(['bash', '-e', '-o', 'pipefail', '-c', script], cwd=root,
                                    env=env, capture_output=True, text=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertFalse(called.exists(), 'notification ran after base64 decoding failed')
            env['REPORT'] = 'e30='
            result = subprocess.run(['bash', '-e', '-o', 'pipefail', '-c', script], cwd=root,
                                    env=env, capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertTrue(called.exists(), 'notification did not run after successful decoding')

    def test_mismatched_failed_and_missing_reports_fail(self):
        for status, report in [(0, self.report('changed')), (1, self.report('unchanged')),
                               (2, self.report('changed')), (1, ''), (1, 'traceback')]:
            with self.subTest(status=status, report=report):
                result, output = self.run_detection(status, report)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(output, '')

    def test_failure_diagnostics_are_encoded(self):
        report = '{"status":"failed","error":"::error::untrusted"}'
        result, output = self.run_detection(2, report)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(output, '')
        self.assertNotIn('::error::untrusted', result.stdout + result.stderr)
        self.assertIn(base64.b64encode(report.encode()).decode(), result.stdout)
        self.assertIn('Acquisition or comparison may have failed', result.stderr)

    def test_unchanged_report_is_not_eligible(self):
        result, output = self.run_detection(0, self.report('unchanged'))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(output, '')


if __name__ == '__main__':
    unittest.main()
