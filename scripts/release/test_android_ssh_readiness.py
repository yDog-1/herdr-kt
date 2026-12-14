import json
import os
from pathlib import Path
import re
import shlex
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time
import unittest


GATE = Path(__file__).resolve().parents[1] / "android-device-e2e.sh"
PRIVATE_TOOLS = ("adb", "avdmanager", "emulator", "gradlew", "curl", "sha256sum",
                 "tar", "ssh-keygen", "sshd", "ssh", "herdr-core", "toybox")


def record(state, event):
    with (state / "events").open("a") as log:
        print(event, file=log)


def listen(port, banner=b""):
    parent = os.getppid()
    with socket.socket() as server:
        server.bind(("127.0.0.1", port))
        server.listen()
        server.settimeout(0.25)
        while os.getppid() == parent:
            try:
                conn, _ = server.accept()
            except TimeoutError:
                continue
            with conn:
                try:
                    conn.sendall(banner)
                except (BrokenPipeError, ConnectionResetError):
                    pass


def tool(name, args):
    state = Path(os.environ["FIXTURE_STATE"])
    mode = os.environ["FIXTURE_MODE"]
    if name == "gradlew":
        apk = Path("build/outputs/apk/androidTest/test.apk")
        apk.parent.mkdir(parents=True)
        apk.touch()
        apk.with_name("output-metadata.json").write_text(json.dumps({"elements": [{"outputFile": apk.name}]}))
    elif name == "tar":
        (Path(args[-1]) / "herdr-core").symlink_to(Path(sys.argv[0]).with_name("herdr-core"))
    elif name == "ssh-keygen":
        key = Path(args[-1])
        key.write_text("fixture client key\n")
        key.with_suffix(".pub").write_text("ssh-rsa fixture\n")
    elif name == "sshd" and args[0] == "-D":
        port = Path(args[-1]).read_text().splitlines()[0].split()[1]
        (state / "sshport").write_text(port)
        banner = {
            "wrong-service": b"not SSH: private-server-output\r\n",
            "truncated-banner": b"SSH-2.0-OpenSSH_fixture\r",
        }.get(mode, b"SSH-2.0-OpenSSH_fixture\r\n")
        listen(int(port), banner)
    elif name == "ssh":
        print("remote port forwarding failed" if "-R" in args else "PTY allocation request failed")
        return 1
    elif name == "avdmanager":
        (state / "avd").write_text(args[args.index("-n") + 1])
    elif name == "emulator":
        (state / "serial").write_text("emulator-" + args[args.index("-port") + 1])
        while True:
            time.sleep(1)
    elif name == "adb":
        port = os.environ["ANDROID_ADB_SERVER_PORT"]
        if args == ["-L", f"tcp:{port}", "nodaemon", "server"]:
            listen(int(port))
            return 0
        serial = state / "serial"
        if not serial.exists():
            return 1
        if args[:6] != ["-H", "127.0.0.1", "-P", port, "-s", serial.read_text()]:
            raise RuntimeError("ADB call did not target the private server and emulator")
        command = args[6:]
        if command == ["shell", "getprop", "sys.boot_completed"]:
            print("1")
        elif command == ["emu", "avd", "name"]:
            print("other-avd" if mode == "wrong-avd" else (state / "avd").read_text())
        elif command[0] == "exec-in":
            record(state, "key staged")
        elif command[:3] == ["shell", "am", "instrument"]:
            record(state, "instrumentation")
            print("INSTRUMENTATION_RESULT: result=ANDROID_SSH_CORE_PASS\nINSTRUMENTATION_CODE: -1")
        elif command[:2] == ["shell", "-T"]:
            shell, *shell_args = shlex.split(command[2])
            if shell != "sh":
                raise RuntimeError("guest SSH probe did not use sh")
            return subprocess.call([shutil.which("dash") or "sh", *shell_args])
        elif command[0] != "install":
            raise RuntimeError("unexpected ADB call")
    elif name == "toybox":
        if args[0] != "nc":
            os.execvp(args[0], args)
        port = (state / "sshport").read_text()
        if args[-2:] != ["10.0.2.2", port]:
            raise RuntimeError("probe did not target the guest alias and owned SSH port")
        with socket.create_connection(("127.0.0.1", int(port)), timeout=1) as host:
            banner = host.recv(255)
        events = state / "events"
        attempts = events.read_text().count("no guest route\n") if events.exists() else 0
        if mode == "unreachable" or (mode == "delayed" and attempts < 2):
            record(state, "no guest route")
            print("ENETUNREACH: private-guest-output", file=sys.stderr)
            return 1
        record(state, "guest received banner")
        sys.stdout.buffer.write(banner)
    return 0


class GuestSshReadinessTest(unittest.TestCase):
    def run_gate(self, mode):
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            launcher = work / "tool"
            launcher.write_text(
                f"#!{sys.executable}\nimport os, runpy, sys\n"
                f"tool = runpy.run_path({str(Path(__file__).resolve())!r})['tool']\n"
                "sys.exit(tool(os.path.basename(sys.argv[0]), sys.argv[1:]))\n"
            )
            launcher.chmod(0o700)
            for name in PRIVATE_TOOLS:
                (work / name).symlink_to(launcher)
            env = dict(os.environ, PATH=f"{work}:{os.environ['PATH']}", HOME=tmp,
                       FIXTURE_STATE=tmp, FIXTURE_MODE=mode)
            # Flag any accidental use of an inherited ADB endpoint in the fixture.
            env.update(ADB_SERVER_SOCKET="tcp:invalid:1", ANDROID_SERIAL="other-device", ANDROID_ADB_SERVER_PORT="1")
            with subprocess.Popen(["bash", GATE], cwd=work, env=env, text=True,
                                  stdout=subprocess.PIPE, stderr=subprocess.PIPE, start_new_session=True) as gate:
                try:
                    stdout, stderr = gate.communicate(timeout=60)
                finally:
                    try:
                        os.killpg(gate.pid, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
            evidence = work / "events"
            return gate.returncode, stdout + stderr, evidence.read_text().splitlines() if evidence.exists() else []

    def test_guest_probe_avoids_bash_only_syntax(self):
        guest = re.search(r"<<'GUEST'[^\n]*\n(.*?)\nGUEST\n", GATE.read_text(), re.DOTALL)
        self.assertIsNotNone(guest, "missing guest SSH probe heredoc")
        self.assertNotRegex(guest[1], r"pipefail|\[\[|\$'")

    def test_no_guest_route_blocks_instrumentation_even_when_host_answers(self):
        code, output, events = self.run_gate("unreachable")
        self.assertNotIn("instrumentation", events, "instrumentation ran without a guest TCP route")
        self.assertNotIn("key staged", events)
        self.assertIn("no guest route", events)
        self.assertEqual(code, 1, output)
        self.assertRegex(output, r"no OpenSSH identification at 10\.0\.2\.2:\d+")
        self.assertNotIn("private-guest-output", output)

    def test_tcp_listener_without_complete_ssh_identification_does_not_open_gate(self):
        for mode in ("wrong-service", "truncated-banner"):
            with self.subTest(mode=mode):
                code, output, events = self.run_gate(mode)
                self.assertNotIn("instrumentation", events)
                self.assertNotIn("key staged", events)
                self.assertIn("guest received banner", events, output)
                self.assertEqual(code, 1, output)
                self.assertNotIn("private-server-output", output)

    def test_instrumentation_waits_for_delayed_guest_and_runs_once_when_ready(self):
        for mode, prior in (("delayed", ["no guest route"] * 2), ("ready", [])):
            with self.subTest(mode=mode):
                code, output, events = self.run_gate(mode)
                self.assertEqual(code, 0, output)
                self.assertEqual(events, [*prior, "guest received banner", "key staged", "instrumentation"])

    def test_wrong_avd_is_not_probed(self):
        code, output, events = self.run_gate("wrong-avd")
        self.assertEqual(code, 1, output)
        self.assertIn("unexpected emulator AVD", output)
        self.assertEqual(events, [])


if __name__ == "__main__":
    unittest.main()
