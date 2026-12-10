#!/usr/bin/env python3
import os
import re
import shutil
import signal
import subprocess
import sys
from types import SimpleNamespace
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
RUNNER = ROOT / "lifecycle.py"
FAKE_CORE = ROOT / "fake_core.py"


class LifecycleTests(unittest.TestCase):
    def invoke(self, *arguments, **environment):
        code = (
            "import sys; "
            f"sys.path.insert(0, {str(ROOT)!r}); "
            "import lifecycle; "
            f"raise SystemExit(lifecycle.main({list(arguments)!r}, _test_binary={str(FAKE_CORE)!r}))"
        )
        return subprocess.run(
            [sys.executable, "-c", code],
            env={**os.environ, **environment},
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            timeout=8,
            check=False,
        )

    def test_uses_isolated_environment_and_cleans_only_its_server(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "invocation.log"
            unrelated_log = Path(directory) / "unrelated.log"
            sessions = Path(str(log) + ".sessions")
            shadow_curl = Path(directory) / "curl"
            shadow_curl.write_text("#!/bin/sh\nexit 99\n")
            shadow_curl.chmod(0o755)
            env = {
                "PATH": f"{directory}{os.pathsep}{os.environ['PATH']}",
                "FAKE_LOG": str(log),
                "FAKE_READY": "1",
                "FAKE_UNRELATED_LOG": str(unrelated_log),
                "HC_SOCKET": "/tmp/inherited-core.sock",
                "HC_SESSION": "inherited-session",
                "HOME": "/tmp/inherited-home",
                "XDG_CONFIG_HOME": "/tmp/inherited-config",
                "XDG_STATE_HOME": "/tmp/inherited-state",
                "XDG_RUNTIME_DIR": "/tmp/inherited-runtime",
            }
            unrelated_env = {**os.environ, "FAKE_LOG": str(unrelated_log), "FAKE_UNRELATED_LOG": str(unrelated_log)}
            unrelated = subprocess.Popen([sys.executable, str(FAKE_CORE), "serve"], env=unrelated_env)
            try:
                deadline = time.monotonic() + 2
                while not unrelated_log.exists() and time.monotonic() < deadline:
                    time.sleep(0.01)
                self.assertTrue(unrelated_log.exists(), "fake unrelated process did not become observable")
                result = self.invoke("--ready-timeout", "1", "--command-timeout", "1", "--", "work", **env)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIsNone(unrelated.poll(), "lifecycle cleanup stopped an unrelated process")
            finally:
                unrelated.terminate()
                unrelated.wait(timeout=3)
            self.assertIn("HC_SOCKET=<unset>", result.stdout)
            self.assertIn("HC_SESSION=build03-", result.stdout)
            self.assertNotIn("inherited-session", result.stdout)
            path_output = next(line for line in result.stdout.splitlines() if line.startswith("PATH="))
            self.assertNotIn(directory, path_output)
            private_root = Path(next(line for line in result.stdout.splitlines() if line.startswith("HOME="))[5:]).parent
            self.assertFalse(private_root.exists(), "successful lifecycle left its private root behind")
            records = log.read_text().splitlines()
            self.assertIn("start", records)
            self.assertIn("hello", records)
            self.assertIn("work", records)
            self.assertIn("stop", records)
            self.assertEqual(records.count("status"), 2)
            session_records = dict(line.split("=", 1) for line in sessions.read_text().splitlines())
            self.assertEqual(session_records["status"], session_records["start"], "status observed another isolated Core")
            self.assertLess(records.index("hello"), records.index("work"))
            self.assertLess(records.index("work"), records.index("stop"))
            self.assertEqual(unrelated_log.read_text(), "unrelated-alive\n")

    def test_readiness_timeout_still_cleans_server(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "invocation.log"
            result = self.invoke(
                "--ready-timeout", "0.2", "--command-timeout", "1", "--", "work",
                FAKE_LOG=str(log), FAKE_READY="0",
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("readiness deadline", result.stderr)
            records = log.read_text().splitlines()
            self.assertEqual(records[0], "start")
            self.assertGreaterEqual(records.count("hello"), 1)
            self.assertEqual(records[-1], "stop")
            self.assertEqual(set(records[1:-1]), {"hello"})

    def test_workload_has_a_finite_deadline_and_still_cleans_server(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "invocation.log"
            result = self.invoke(
                "--ready-timeout", "1", "--command-timeout", "0.2", "--", "hang",
                FAKE_LOG=str(log), FAKE_READY="1",
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("command deadline", result.stderr)
            self.assertEqual(log.read_text().splitlines(), ["start", "hello", "status", "status", "hang", "stop"])

    def test_termination_signal_still_cleans_server(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "invocation.log"
            environment = {
                **os.environ,
                "FAKE_LOG": str(log),
                "FAKE_READY": "1",
            }
            arguments = ["--ready-timeout", "1", "--command-timeout", "10", "--", "hang"]
            code = (
                "import sys; "
                f"sys.path.insert(0, {str(ROOT)!r}); "
                "import lifecycle; "
                f"raise SystemExit(lifecycle.main({arguments!r}, _test_binary={str(FAKE_CORE)!r}))"
            )
            runner = subprocess.Popen(
                [sys.executable, "-c", code],
                env=environment,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
            )
            try:
                deadline = time.monotonic() + 3
                while time.monotonic() < deadline:
                    if log.exists() and "hang" in log.read_text().splitlines():
                        break
                    time.sleep(0.01)
                self.assertIn("hang", log.read_text().splitlines())
                runner.send_signal(signal.SIGTERM)
                _, stderr = runner.communicate(timeout=5)
                self.assertEqual(runner.returncode, 130, stderr)
                self.assertEqual(log.read_text().splitlines(), ["start", "hello", "status", "status", "hang", "stop"])
            finally:
                if runner.poll() is None:
                    runner.kill()
                    runner.wait(timeout=3)

    def test_failed_start_attempt_still_invokes_cleanup(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "invocation.log"
            result = self.invoke(
                "--ready-timeout", "1", "--command-timeout", "1", "--", "work",
                FAKE_LOG=str(log), FAKE_READY="1", FAKE_START_FAIL="1",
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("Core server start failed", result.stderr)
            self.assertEqual(log.read_text().splitlines(), ["start", "stop"])

    def test_download_disables_user_curl_configuration(self):
        import lifecycle

        with tempfile.TemporaryDirectory() as directory:
            expected_hash = "0" * 64
            completed = subprocess.CompletedProcess([], 1, "", "download failed")
            with patch.object(lifecycle, "trusted_executable", return_value="/usr/bin/curl"), patch.object(
                lifecycle.subprocess, "run", return_value=completed
            ) as run:
                with self.assertRaisesRegex(RuntimeError, "download failed"):
                    lifecycle.download_pinned(Path(directory), "https://invalid.example/core.tar.gz", expected_hash)
            self.assertEqual(run.call_args.args[0][1], "--disable")

    def test_trusted_executable_rejects_writable_parent(self):
        import lifecycle

        with tempfile.TemporaryDirectory() as directory:
            executable = Path(directory) / "curl"
            executable.write_text("#!/bin/sh\nexit 0\n")
            executable.chmod(0o755)
            original_stat = Path.stat

            def stat_with_root_owned_executable(path, *args, **kwargs):
                if path == executable:
                    return SimpleNamespace(st_uid=0, st_mode=0o555)
                return original_stat(path, *args, **kwargs)

            with patch.object(lifecycle, "trusted_path", return_value="/usr/bin"), patch.object(
                lifecycle.shutil, "which", return_value=str(executable)
            ), patch.object(Path, "stat", stat_with_root_owned_executable):
                with self.assertRaisesRegex(RuntimeError, "outside trusted directories"):
                    lifecycle.trusted_executable("curl", "/usr/bin")

    def test_trusted_executable_rejects_writable_store_file(self):
        import lifecycle

        store_executable = Path("/nix/store/test-curl/bin/curl")
        with patch.object(lifecycle, "trusted_path", return_value="/nix/store/test-curl/bin"), patch.object(
            lifecycle.shutil, "which", return_value="/tmp/curl"
        ), patch.object(Path, "resolve", return_value=store_executable), patch.object(
            lifecycle, "trusted_directory", return_value=store_executable.parent
        ), patch.object(
            Path, "stat", return_value=SimpleNamespace(st_uid=0, st_mode=0o100777)
        ), patch.object(lifecycle.os, "access", return_value=True):
            with self.assertRaisesRegex(RuntimeError, "untrusted curl executable"):
                lifecycle.trusted_executable("curl", "/nix/store/test-curl/bin")

    def test_inherited_path_cannot_select_curl(self):
        from lifecycle import trusted_executable

        with tempfile.TemporaryDirectory() as directory:
            fake = Path(directory) / "curl"
            fake.write_text("#!/bin/sh\nexit 99\n")
            fake.chmod(0o755)
            resolved = trusted_executable("curl", f"{directory}{os.pathsep}{os.environ['PATH']}")
            self.assertNotEqual(Path(resolved).resolve(), fake.resolve())
            self.assertEqual(Path(resolved).stat().st_uid, 0)

    def test_rejects_non_finite_deadlines(self):
        for flag, value in (("--ready-timeout", "inf"), ("--command-timeout", "nan")):
            with self.subTest(flag=flag, value=value), tempfile.TemporaryDirectory() as directory:
                log = Path(directory) / "invocation.log"
                result = self.invoke(
                    flag, value, "--", "work", FAKE_LOG=str(log), FAKE_READY="1",
                )
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("deadlines must be finite and positive", result.stderr)
                self.assertFalse(log.exists(), "Core was started for an invalid deadline")

    def test_cli_rejects_binary_substitution(self):
        result = subprocess.run(
            [sys.executable, str(RUNNER), "--test-binary", str(FAKE_CORE), "--", "work"],
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            timeout=3,
            check=False,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("unrecognized arguments", result.stderr)

    def test_stop_failure_is_reported_and_preserves_diagnostics(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "invocation.log"
            result = self.invoke(
                "--ready-timeout", "1", "--command-timeout", "1", "--", "work",
                FAKE_LOG=str(log), FAKE_READY="1", FAKE_STOP_FAIL="1",
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("cleanup failed", result.stderr)
            self.assertIn("diagnostics preserved at", result.stderr)
            self.assertEqual(log.read_text().splitlines()[-1], "stop")
            preserved = re.search(r"diagnostics preserved at ([^:]+):", result.stderr)
            self.assertIsNotNone(preserved, result.stderr)
            root = Path(preserved.group(1))
            self.assertTrue(root.is_dir())
            shutil.rmtree(root)

    def test_rejects_wrong_core_version_without_starting_server(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "invocation.log"
            result = self.invoke(
                "--ready-timeout", "1", "--command-timeout", "1", "--", "work",
                FAKE_LOG=str(log), FAKE_VERSION="hc 9.9.9",
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("pinned hc 0.1.23", result.stderr)
            self.assertFalse(log.exists())


if __name__ == "__main__":
    unittest.main(verbosity=2)
