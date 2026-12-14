#!/usr/bin/env python3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
from run_codec_interop import TEST_ID, main, validate_report

TEST_NAMES = {
    "exchangesPlainHelloWithThePinnedCoreUsingTheSdkCodec[jvm]",
    "exchangesFramedTerminalListWithThePinnedCoreUsingTheBinaryCodec[jvm]",
}


class InteropReportTests(unittest.TestCase):
    def write_report(self, directory: Path, *, skipped: int = 0) -> Path:
        report = directory / "result.xml"
        report.write_text(
            f'<testsuite tests="2" skipped="{skipped}" failures="0" errors="0">'
            + "".join(f'<testcase classname="{TEST_ID}" name="{name}" />' for name in TEST_NAMES)
            + "</testsuite>"
        )
        return report

    def test_accepts_both_executed_interop_tests(self):
        with tempfile.TemporaryDirectory() as directory:
            self.assertEqual(validate_report(self.write_report(Path(directory))), (2, 0, 0, 0))

    def test_rejects_a_skipped_interop_test(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaisesRegex(RuntimeError, "no skips or failures"):
                validate_report(self.write_report(Path(directory), skipped=1))

    def test_rejects_operator_gradle_home_before_running_gradle(self):
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "result.xml"
            with (
                patch.dict(
                    "os.environ",
                    {"HOME": "/home/operator", "GRADLE_USER_HOME": "/home/operator/.gradle"},
                ),
                patch("run_codec_interop.REPORT", report),
                patch(
                    "run_codec_interop.subprocess.run",
                    return_value=subprocess.CompletedProcess([], 1),
                ) as gradle,
            ):
                self.assertEqual(main(), 1)
                gradle.assert_not_called()

    def test_rejects_a_missing_report(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaisesRegex(RuntimeError, "did not produce its result report"):
                validate_report(Path(directory) / "missing.xml")


if __name__ == "__main__":
    unittest.main(verbosity=2)
