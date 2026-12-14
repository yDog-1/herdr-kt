import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

GUARD = Path(__file__).with_name('credential_xml_guard.py')
CLASS = 'jp.ydog.herdr.kt.transport.ssh.SshExecTransportTest'
NAMES = (
    'rejectsAWrongPasswordWithoutLeakingCredentials[jvm]',
    'passwordAuthenticationDoesNotExposeCredentialsInJschLogsOrExceptions[jvm]',
    'authenticatesWithAnEncryptedKeyFileAndHidesThePassphrase[jvm]',
    'publicKeyConnectionDoesNotPersistCredentialsInKnownHosts[jvm]',
)
MARKER = 'key-passphrase-canary-5d2'


class CredentialXmlGuardTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.report = self.root / 'TEST-ssh.xml'
        self.cases = ''.join(f'<testcase classname="{CLASS}" name="{name}"/>' for name in NAMES)
        self.cases += ('<testcase classname="jp.ydog.herdr.kt.transport.ssh.SshPasswordDiagnosticsTest" '
                       'name="successfulPasswordKeepsCredentialsAndTrafficOutOfDiagnosticsAndPersistsOnlyThePublicHostKey[jvm]"/>')
        self.report.write_text(f'<testsuite>{self.cases}</testsuite>')

    def run_guard(self):
        return subprocess.run([sys.executable, str(GUARD), str(self.root)], capture_output=True, text=True)

    def test_accepts_complete_safe_report(self):
        self.assertEqual(0, self.run_guard().returncode)

    def test_rejects_marker_without_echoing_it(self):
        self.report.write_text(f'<testsuite>{self.cases}<system-out>{MARKER}</system-out></testsuite>')
        result = self.run_guard()
        self.assertNotEqual(0, result.returncode)
        self.assertNotIn(MARKER, result.stdout + result.stderr)

    def test_rejects_password_diagnostics_markers_without_echoing(self):
        for marker in ('synthetic-password-success-4b21', 'synthetic-exec-traffic-90d3'):
            self.report.write_text(f'<testsuite>{self.cases}<system-out>{marker}</system-out></testsuite>')
            result = self.run_guard()
            self.assertNotEqual(0, result.returncode)
            self.assertNotIn(marker, result.stdout + result.stderr)

    def test_rejects_escaped_marker(self):
        encoded = MARKER.replace('-', '&#45;')
        self.report.write_text(f'<testsuite>{self.cases}<system-err>{encoded}</system-err></testsuite>')
        self.assertNotEqual(0, self.run_guard().returncode)

    def test_requires_all_cases_to_pass(self):
        for case in ('<skipped/>', '<failure/>', '<error/>'):
            self.report.write_text(f'<testsuite>{self.cases.replace("/>", ">" + case + "</testcase>", 1)}</testsuite>')
            self.assertNotEqual(0, self.run_guard().returncode)
        self.report.write_text('<testsuite/>')
        self.assertNotEqual(0, self.run_guard().returncode)

    @unittest.skipUnless(os.environ.get('SSH_XML_TREE'), 'set SSH_XML_TREE to test emitted reports')
    def test_emitted_reports_and_injected_leaks(self):
        shutil.copytree(os.environ['SSH_XML_TREE'], self.root, dirs_exist_ok=True)
        self.report.unlink()
        result = self.run_guard()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        report = next(self.root.rglob('*.xml'))
        original = report.read_text()
        for marker in ('correct-horse-battery-42', 'wrong-password-canary-8c1',
                       'key-passphrase-canary-5d2', 'wrong-passphrase-canary-1a7',
                       'synthetic-password-success-4b21', 'synthetic-exec-traffic-90d3'):
            report.write_text(original.replace('</testsuite>', f'<system-out>{marker}</system-out></testsuite>'))
            result = self.run_guard()
            self.assertNotEqual(0, result.returncode)
            self.assertNotIn(marker, result.stdout + result.stderr)

    def test_rejects_missing_or_malformed_reports(self):
        self.report.unlink()
        self.assertNotEqual(0, self.run_guard().returncode)
        self.report.write_text('<testsuite>')
        self.assertNotEqual(0, self.run_guard().returncode)


if __name__ == '__main__':
    unittest.main()
