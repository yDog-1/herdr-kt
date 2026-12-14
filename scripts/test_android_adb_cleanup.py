import ctypes
import os
from pathlib import Path
import shlex
import socket
import subprocess
import sys
import tempfile
import time
import unittest


GATE = Path(__file__).with_name("android-device-e2e.sh").resolve()


def listening(port):
    with socket.socket() as client:
        client.settimeout(0.2)
        return client.connect_ex(("127.0.0.1", int(port))) == 0


def children(pid):
    return list(map(int, Path(f"/proc/{pid}/task/{pid}/children").read_text().split()))


def probe(mode, evidence, adopter, home):
    port = os.environ["ANDROID_ADB_SERVER_PORT"]
    if mode == "implicit":
        start = subprocess.run(["adb", "start-server"], timeout=10)
        Path(evidence).write_text(f"{start.returncode} {int(listening(port))}")
        sys.exit(42)
    with subprocess.Popen(["adb", "-L", f"tcp:{port}", "nodaemon", "server"]) as primary:
        try:
            deadline = time.monotonic() + 5
            while not listening(port):
                if primary.poll() is not None or time.monotonic() >= deadline:
                    raise RuntimeError("initial private adb did not listen")
                time.sleep(0.05)
        finally:
            primary.terminate()
            primary.wait(timeout=5)
    env = dict(os.environ)
    env.pop("ADB_SERVER_SOCKET", None)
    if mode == "foreign":
        env.update(ANDROID_USER_HOME=home, ANDROID_AVD_HOME=home)
    subprocess.run(["adb", "start-server"], env=env, timeout=10, check=True)
    [replacement] = [
        pid for pid in children(adopter)
        if Path(f"/proc/{pid}/cmdline").read_bytes().split(b"\0")[1:5]
        == [b"-L", f"tcp:{port}".encode(), b"fork-server", b"server"]
    ]
    if not listening(port):
        raise RuntimeError("detached replacement did not listen")
    Path(evidence).write_text(f"{port} {replacement}")
    sys.exit(42)


class CleanupTest(unittest.TestCase):
    def setUp(self):
        # Adopt the daemon from the test runner so the test can reap it even on Red.
        if ctypes.CDLL(None, use_errno=True).prctl(36, 1, 0, 0, 0) != 0:
            raise OSError(ctypes.get_errno(), "PR_SET_CHILD_SUBREAPER")

    def run_gate(self, mode):
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            evidence = work / "evidence"
            args = [sys.executable, str(Path(__file__).resolve()), "--probe",
                    mode, str(evidence), str(os.getpid()), tmp]
            gradle = work / "gradlew"
            gradle.write_text(f"#!/bin/sh\nexec {shlex.join(args)}\n")
            gradle.chmod(0o700)
            env = dict(os.environ, HOME=tmp)
            try:
                run = subprocess.run(
                    ["bash", GATE], cwd=work, env=env, capture_output=True, text=True, timeout=30
                )
                self.assertEqual(run.returncode, 42, run.stdout + run.stderr)
                first, second = evidence.read_text().split()
                if mode == "implicit":
                    self.assertEqual(second, "0", "implicit adb started a daemon without an owner")
                    self.assertNotEqual(first, "0", "implicit adb start-server did not fail closed")
                    return
                port, pid = first, int(second)
                if mode == "foreign":
                    self.assertTrue(listening(port), "unrelated adb on the same endpoint was stopped")
                    self.assertEqual(os.waitpid(pid, os.WNOHANG), (0, 0))
                else:
                    self.assertFalse(listening(port), "fixture-owned detached adb replacement is still listening")
                    self.assertEqual(os.waitpid(pid, os.WNOHANG)[0], pid, "replacement did not exit")
            finally:
                for pid in children(os.getpid()):
                    os.kill(pid, 9)
                    os.waitpid(pid, 0)

    def test_implicit_adb_fails_closed_without_a_server(self):
        self.run_gate("implicit")

    def test_stops_fixture_owned_detached_replacement(self):
        self.run_gate("owned")

    def test_leaves_an_unrelated_server_on_the_same_endpoint_alive(self):
        self.run_gate("foreign")


if __name__ == "__main__":
    if sys.argv[1:2] == ["--probe"]:
        probe(*sys.argv[2:])
    unittest.main()
