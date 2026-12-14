import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

GUARD = Path(__file__).with_name('artifact_credential_guard.py')
MARKERS = ('correct-horse-battery-42', 'wrong-password-canary-8c1',
           'key-passphrase-canary-5d2', 'wrong-passphrase-canary-1a7',
           'synthetic-password-success-4b21', 'synthetic-exec-traffic-90d3',
           'synthetic-key-path-a913', 'synthetic-unauthorized-key-path-7d4e',
           'synthetic-invalid-key-path-0b97', 'synthetic-missing-key-path-707d',
           'synthetic-invalid-key-material-9f3d', 'synthetic-key-passphrase-838c',
           'synthetic-key-wrong-passphrase-46e2')


class ArtifactCredentialGuardTest(unittest.TestCase):
    def test_each_artifact_class_rejects_literal_and_escaped_markers_without_echo(self):
        for name in ('TEST-unit.xml', 'TEST-core.xml', 'summary.json', 'summary.md',
                     'release-report.json', 'instrumentation.txt'):
            with self.subTest(artifact=name), tempfile.TemporaryDirectory() as tmp:
                path = Path(tmp) / name
                path.write_text('safe evidence')
                self.assertEqual(0, subprocess.run([sys.executable, GUARD, path], capture_output=True).returncode)
                for marker in MARKERS:
                    for value in (marker, marker.replace('-', '&#45;'), marker.replace('-', r'\u002d', 1)):
                        path.write_text('evidence ' + value)
                        result = subprocess.run([sys.executable, GUARD, path], capture_output=True, text=True)
                        self.assertNotEqual(0, result.returncode)
                        self.assertNotIn(marker, result.stdout + result.stderr)
                        self.assertNotIn(value, result.stdout + result.stderr)

    def test_rejects_marker_in_filename_json_escape_and_double_html_escape(self):
        marker = MARKERS[0]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            path = root / ('evidence-' + marker)
            path.write_text('safe')
            result = subprocess.run([sys.executable, GUARD, root], capture_output=True, text=True)
            self.assertNotEqual(0, result.returncode)
            self.assertNotIn(marker, result.stdout + result.stderr)
            path.unlink()
            path = root / 'safe.json'
            for value in (marker.replace('c', r'\u0063', 1), marker.replace('-', '&amp;#45;')):
                path.write_text(value)
                result = subprocess.run([sys.executable, GUARD, path], capture_output=True, text=True)
                self.assertNotEqual(0, result.returncode)
                self.assertNotIn(marker, result.stdout + result.stderr)
                self.assertNotIn(value, result.stdout + result.stderr)

    def test_missing_empty_and_symlink_fail_closed(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.assertNotEqual(0, subprocess.run([sys.executable, GUARD, root / 'missing'], capture_output=True).returncode)
            self.assertNotEqual(0, subprocess.run([sys.executable, GUARD, root], capture_output=True).returncode)
            file = root / 'ok'
            file.write_text('ok')
            link = root / 'link'
            link.symlink_to(file)
            self.assertNotEqual(0, subprocess.run([sys.executable, GUARD, link], capture_output=True).returncode)


if __name__ == '__main__':
    unittest.main()
