#!/usr/bin/env python3
import array
import os
import re
import selectors
import socket
import shutil
import signal
import subprocess
import sys
from types import SimpleNamespace
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
import lifecycle

RUNNER = ROOT / "lifecycle.py"
FAKE_CORE = ROOT / "fake_core.py"


class LifecycleTests(unittest.TestCase):
    def launch(self, *arguments, **environment):
        code = (
            "import sys; "
            f"sys.path.insert(0, {str(ROOT)!r}); "
            "import lifecycle; "
            f"raise SystemExit(lifecycle.main({list(arguments)!r}, _test_binary={str(FAKE_CORE)!r}))"
        )
        return subprocess.Popen(
            [sys.executable, "-c", code],
            env={**os.environ, **environment},
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )

    def stop_runner(self, process):
        if process.poll() is not None:
            return
        process.terminate()
        try:
            process.communicate(timeout=3)
        except subprocess.TimeoutExpired:
            process.kill()
            process.communicate(timeout=3)

    def make_pidfd_child_source(self, marker, socket_path, identity_variable):
        return (
            "import array, os, signal, socket, time; "
            f"open({str(marker)!r}, 'w').write(os.environ[{identity_variable!r}]); "
            "client = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM); "
            f"client.connect({str(socket_path)!r}); "
            "pidfd = os.pidfd_open(os.getpid()); "
            "client.sendmsg([b'p'], [(socket.SOL_SOCKET, socket.SCM_RIGHTS, array.array('i', [pidfd]))]); "
            "client.close(); os.close(pidfd); "
            "signal.signal(signal.SIGTERM, signal.SIG_IGN); time.sleep(30)"
        )

    def open_pidfd_listener(self, path):
        listener = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        listener.bind(str(path))
        listener.listen(1)
        listener.settimeout(3)
        return listener

    def receive_child_pidfd(self, listener, marker, expected_identity):
        deadline = time.monotonic() + 2
        while not Path(marker).is_file() and time.monotonic() < deadline:
            time.sleep(0.01)
        self.assertTrue(Path(marker).is_file(), "workload child did not identify itself")
        self.assertEqual(Path(marker).read_text(), expected_identity)
        connection, _ = listener.accept()
        with connection:
            message, ancillary, flags, _ = connection.recvmsg(1, socket.CMSG_SPACE(array.array("i").itemsize))
        self.assertEqual(message, b"p")
        self.assertEqual(flags & socket.MSG_CTRUNC, 0)
        received = array.array("i")
        for level, kind, data in ancillary:
            if level == socket.SOL_SOCKET and kind == socket.SCM_RIGHTS:
                received.frombytes(data[: len(data) - len(data) % received.itemsize])
        self.assertEqual(len(received), 1, "fixture child did not send exactly one pidfd")
        return received[0]

    def invoke(self, *arguments, _timeout=8, **environment):
        process = self.launch(*arguments, **environment)
        try:
            stdout, stderr = process.communicate(timeout=_timeout)
        except subprocess.TimeoutExpired:
            self.stop_runner(process)
            raise
        return subprocess.CompletedProcess(process.args, process.returncode, stdout, stderr)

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

    def test_workload_receives_the_pinned_executable_path(self):
        with tempfile.TemporaryDirectory() as directory:
            result = self.invoke(
                "--ready-timeout", "1", "--command-timeout", "1", "--", "work",
                FAKE_LOG=str(Path(directory) / "invocation.log"), FAKE_READY="1",
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            executable_output = next(
                (line for line in result.stdout.splitlines() if line.startswith("HERDR_CORE_EXECUTABLE=")),
                "HERDR_CORE_EXECUTABLE=<unset>",
            )
            self.assertEqual(executable_output, f"HERDR_CORE_EXECUTABLE={FAKE_CORE.resolve()}")

    def test_external_workload_runs_inside_the_isolated_lifecycle(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "invocation.log"
            script = (
                "import os; print(os.environ['HC_SESSION']); print(os.environ['HOME']); "
                "print(os.environ['HERDR_CORE_EXECUTABLE']); print(os.environ.get('GRADLE_USER_HOME', '<unset>'))"
            )
            result = self.invoke(
                "--ready-timeout", "1", "--command-timeout", "1",
                "--workload-command", sys.executable, "-c", script,
                FAKE_LOG=str(log), FAKE_READY="1",
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("build03-", result.stdout)
            self.assertIn(str(FAKE_CORE.resolve()), result.stdout)
            gradle_home = result.stdout.splitlines()[3]
            isolated_home = Path(result.stdout.splitlines()[1]).parent / "gradle-home"
            self.assertEqual(gradle_home, str(isolated_home))
            self.assertEqual(log.read_text().splitlines(), ["start", "hello", "status", "status", "stop"])

    def test_external_workload_timeout_kills_its_child_processes(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "invocation.log"
            child_pid_file = Path(directory) / "child.pid"
            pidfd_socket = Path(directory) / "child.pidfd"
            listener = self.open_pidfd_listener(pidfd_socket)
            child = self.make_pidfd_child_source(child_pid_file, pidfd_socket, "FAKE_LOG")
            parent = (
                f"import subprocess, sys, time; subprocess.Popen([sys.executable, '-c', {child!r}], "
                "stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True); time.sleep(30)"
            )
            runner = self.launch(
                "--ready-timeout", "1", "--command-timeout", "0.4",
                "--workload-command", sys.executable, "-c", parent,
                FAKE_LOG=str(log), FAKE_READY="1",
            )
            child_pidfd = None
            try:
                deadline = time.monotonic() + 3
                while not child_pid_file.exists() and runner.poll() is None and time.monotonic() < deadline:
                    time.sleep(0.01)
                self.assertTrue(child_pid_file.exists(), "workload child did not start")
                try:
                    child_pidfd = self.receive_child_pidfd(listener, child_pid_file, str(log))
                except ProcessLookupError:
                    child_pidfd = None
                stdout, stderr = runner.communicate(timeout=3)
                self.assertNotEqual(runner.returncode, 0)
                self.assertIn("workload deadline exceeded", stderr)
                if child_pidfd is not None:
                    with selectors.DefaultSelector() as selector:
                        selector.register(child_pidfd, selectors.EVENT_READ)
                        self.assertTrue(selector.select(0.5), "timed-out external workload left its child running")
            finally:
                if child_pidfd is not None:
                    try:
                        signal.pidfd_send_signal(child_pidfd, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                    os.close(child_pidfd)
                listener.close()
                if runner.poll() is None:
                    self.stop_runner(runner)

    def test_run_workload_waits_for_untagged_namespace_child_exit(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            child_marker = root / "child.identity"
            pidfd_socket = root / "child.pidfd"
            listener = self.open_pidfd_listener(pidfd_socket)
            log = root / "fake.log"
            child = self.make_pidfd_child_source(child_marker, pidfd_socket, "FAKE_LOG")
            parent = (
                f"import os, subprocess, sys, time; subprocess.Popen([sys.executable, '-c', {child!r}], "
                "env={key: value for key, value in os.environ.items() if key != 'HERDR_BUILD03_WORKLOAD_ID'}, "
                "stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True); time.sleep(30)"
            )
            executable = lifecycle.PinnedExecutable(FAKE_CORE.resolve(), "0.1.23", "test", "test")
            context = lifecycle.LifecycleContext(root, "build03-test", executable, "", {"FAKE_LOG": str(log)})
            outcome = {}

            def run_workload():
                try:
                    lifecycle.run_workload(context, [sys.executable, "-c", parent], 2)
                except BaseException as error:
                    outcome["error"] = error

            worker = threading.Thread(target=run_workload)
            worker.start()
            child_pidfd = None
            try:
                child_pidfd = self.receive_child_pidfd(listener, child_marker, str(log))
                worker.join(timeout=4)
                self.assertFalse(worker.is_alive(), "run_workload did not finish after its deadline")
                self.assertIsInstance(outcome.get("error"), RuntimeError)
                self.assertIn("workload deadline exceeded", str(outcome["error"]))
                with selectors.DefaultSelector() as selector:
                    selector.register(child_pidfd, selectors.EVENT_READ)
                    self.assertTrue(
                        selector.select(0),
                        "run_workload returned before the detached namespace child exited",
                    )
            finally:
                if worker.is_alive():
                    worker.join(timeout=3)
                if child_pidfd is not None:
                    try:
                        signal.pidfd_send_signal(child_pidfd, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                    os.close(child_pidfd)
                listener.close()

    def test_timeout_kills_child_that_strips_identity_and_starts_new_session(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "invocation.log"
            child_pid_file = Path(directory) / "child.pid"
            pidfd_socket = Path(directory) / "child.pidfd"
            listener = self.open_pidfd_listener(pidfd_socket)
            child = self.make_pidfd_child_source(child_pid_file, pidfd_socket, "FAKE_LOG")
            parent = (
                f"import os, subprocess, sys, time; subprocess.Popen([sys.executable, '-c', {child!r}], "
                "env={key: value for key, value in os.environ.items() if key != 'HERDR_BUILD03_WORKLOAD_ID'}, "
                "stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True); time.sleep(30)"
            )
            runner = self.launch(
                "--ready-timeout", "1", "--command-timeout", "0.4",
                "--workload-command", sys.executable, "-c", parent,
                FAKE_LOG=str(log), FAKE_READY="1",
            )
            child_pidfd = None
            try:
                deadline = time.monotonic() + 3
                while not child_pid_file.exists() and runner.poll() is None and time.monotonic() < deadline:
                    time.sleep(0.01)
                self.assertTrue(child_pid_file.exists(), "workload child did not start")
                child_pidfd = self.receive_child_pidfd(listener, child_pid_file, str(log))
                stdout, stderr = runner.communicate(timeout=3)
                self.assertNotEqual(runner.returncode, 0)
                self.assertIn("workload deadline exceeded", stderr)
                with selectors.DefaultSelector() as selector:
                    selector.register(child_pidfd, selectors.EVENT_READ)
                    self.assertTrue(
                        selector.select(0),
                        "timeout cleanup returned before an untagged child in a separate session exited",
                    )
            finally:
                if child_pidfd is not None:
                    try:
                        signal.pidfd_send_signal(child_pidfd, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                    os.close(child_pidfd)
                listener.close()
                if runner.poll() is None:
                    self.stop_runner(runner)

    def test_invoke_timeout_lets_lifecycle_cleanup_core(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "invocation.log"
            with self.assertRaises(subprocess.TimeoutExpired):
                self.invoke(
                    "--ready-timeout", "1", "--command-timeout", "30", "--", "hang",
                    _timeout=0.2, FAKE_LOG=str(log), FAKE_READY="1",
                )
            self.assertEqual(log.read_text().splitlines()[-1], "stop")

    def test_successful_workload_stops_untagged_children_before_core_shutdown(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "invocation.log"
            child_pid_file = Path(directory) / "child.pid"
            pidfd_socket = Path(directory) / "child.pidfd"
            listener = self.open_pidfd_listener(pidfd_socket)
            allow_exit_file = Path(directory) / "allow-exit"
            child = self.make_pidfd_child_source(child_pid_file, pidfd_socket, "FAKE_LOG")
            parent = f"""import os, pathlib, subprocess, sys, time
subprocess.Popen(
    [sys.executable, '-c', {child!r}],
    env={{key: value for key, value in os.environ.items() if key != 'HERDR_BUILD03_WORKLOAD_ID'}},
    start_new_session=True,
)
deadline = time.monotonic() + 3
while not pathlib.Path({str(allow_exit_file)!r}).exists() and time.monotonic() < deadline:
    time.sleep(0.01)
"""
            runner = self.launch(
                "--ready-timeout", "1", "--command-timeout", "3",
                "--workload-command", sys.executable, "-c", parent,
                FAKE_LOG=str(log), FAKE_READY="1",
            )
            child_pidfd = None
            try:
                deadline = time.monotonic() + 2
                while not child_pid_file.exists() and runner.poll() is None and time.monotonic() < deadline:
                    time.sleep(0.01)
                self.assertTrue(child_pid_file.exists(), "successful workload child did not start")
                child_pidfd = self.receive_child_pidfd(listener, child_pid_file, str(log))
                allow_exit_file.touch()
                stdout, stderr = runner.communicate(timeout=4)
                self.assertEqual(runner.returncode, 0, stderr)
                with selectors.DefaultSelector() as selector:
                    selector.register(child_pidfd, selectors.EVENT_READ)
                    self.assertTrue(selector.select(0), "successful workload left its untagged child running")
                self.assertEqual(log.read_text().splitlines()[-1], "stop")
            finally:
                if child_pidfd is not None:
                    try:
                        signal.pidfd_send_signal(child_pidfd, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                    os.close(child_pidfd)
                listener.close()
                self.stop_runner(runner)

    def test_timeout_does_not_wait_for_an_unidentified_pipe_holder(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "invocation.log"
            child_pid_file = Path(directory) / "child.pid"
            pidfd_socket = Path(directory) / "child.pidfd"
            listener = self.open_pidfd_listener(pidfd_socket)
            child = self.make_pidfd_child_source(child_pid_file, pidfd_socket, "FAKE_LOG")
            parent = (
                f"import os, subprocess, sys, time; subprocess.Popen([sys.executable, '-c', {child!r}], "
                "env={key: value for key, value in os.environ.items() if key != 'HERDR_BUILD03_WORKLOAD_ID'}, "
                "start_new_session=True); time.sleep(30)"
            )
            runner = self.launch(
                "--ready-timeout", "1", "--command-timeout", "0.4",
                "--workload-command", sys.executable, "-c", parent,
                FAKE_LOG=str(log), FAKE_READY="1",
            )
            child_pidfd = None
            try:
                deadline = time.monotonic() + 3
                while not child_pid_file.exists() and runner.poll() is None and time.monotonic() < deadline:
                    time.sleep(0.01)
                self.assertTrue(child_pid_file.exists(), "workload child did not start")
                child_pidfd = self.receive_child_pidfd(listener, child_pid_file, str(log))
                try:
                    stdout, stderr = runner.communicate(timeout=2)
                except subprocess.TimeoutExpired:
                    self.fail("timeout cleanup waited for an escaped child's inherited output pipes")
                self.assertNotEqual(runner.returncode, 0)
                self.assertIn("workload deadline exceeded", stderr)
                self.assertIn("stop", log.read_text().splitlines(), "Core cleanup did not complete")
                with selectors.DefaultSelector() as selector:
                    selector.register(child_pidfd, selectors.EVENT_READ)
                    self.assertTrue(selector.select(0), "runner returned before the pipe holder exited")
            finally:
                if child_pidfd is not None:
                    try:
                        signal.pidfd_send_signal(child_pidfd, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                    os.close(child_pidfd)
                listener.close()
                if runner.poll() is None:
                    self.stop_runner(runner)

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
                    self.stop_runner(runner)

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
