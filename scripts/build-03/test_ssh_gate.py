import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import lifecycle

GATE = Path(__file__).with_name('ssh_gate.py')
NAMES = [
    'helloAndDiscoverRunThroughTheDedicatedSshServer',
    'framedHelloSwitchesModeThroughTheDedicatedSshServer',
    'rejectsAnUnknownHostKeyWithoutTrustingIt',
    'firstUseRegistersTheKeyAndLaterConnectionsTrustTheFile',
    'rejectsAChangedHostKeyAfterFirstUseUnderEveryPolicy',
    'rejectsKeyAuthenticationFailureWithoutDisclosingTheCredential',
    'cancellingABlockedReadClosesTheTransportWithoutLeakingSessions',
    'cancellingAPendingRpcReturnsPromptlyWithoutClosingTheSession',
    'releasesAPendingRpcWhenTheServerDisconnects',
]


class SshGateTest(unittest.TestCase):
    def check_report(self, cases):
        with tempfile.TemporaryDirectory() as root:
            report = Path(root) / 'report.xml'
            report.write_text('<testsuite>' + ''.join(cases) + '</testsuite>')
            return subprocess.run([sys.executable, str(GATE), '--verify-report', str(report)], capture_output=True, text=True)

    def test_complete_report_passes(self):
        result = self.check_report([f'<testcase name="{name}"/>' for name in NAMES])
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_wrong_archive_checksum_is_rejected(self):
        with tempfile.TemporaryDirectory() as root:
            def fake_download(command, **kwargs):
                Path(command[command.index('--output') + 1]).write_bytes(b'not the pinned archive')
                return subprocess.CompletedProcess(command, 0, '', '')

            with patch.object(lifecycle, 'trusted_executable', return_value='/usr/bin/curl'), patch.object(
                lifecycle.subprocess, 'run', side_effect=fake_download
            ):
                with self.assertRaisesRegex(RuntimeError, 'SHA-256 mismatch'):
                    lifecycle.download_pinned(Path(root), 'https://invalid.example/core', '0' * 64)
            self.assertFalse((Path(root) / 'herdr-core').exists())

    def test_missing_or_skipped_case_fails(self):
        for cases in ([f'<testcase name="{name}"/>' for name in NAMES[:-1]],
                      [f'<testcase name="{name}">' + ('<skipped/>' if name == NAMES[0] else '') + '</testcase>' for name in NAMES]):
            with self.subTest(cases=cases):
                result = self.check_report(cases)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('SSH E2E', result.stderr)


if __name__ == '__main__':
    unittest.main()
