#!/usr/bin/env python3
import argparse
import array
import hashlib
import json
import math
import os
import re
import shutil
import signal
import selectors
import secrets
import socket
import stat
import subprocess
import sys
import tarfile
import tempfile
import time
from dataclasses import dataclass
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
LOCK = REPO / "upstream.lock"


TRUSTED_ROOTS = (
    Path("/nix/store"), Path("/usr/bin"), Path("/bin"),
    Path("/run/current-system/sw/bin"), Path("/nix/var/nix/profiles/default/bin"),
)


def trusted_directory(path: Path) -> Path | None:
    directory = path.resolve()
    if not any(directory == root or root in directory.parents for root in TRUSTED_ROOTS):
        return None
    if not directory.is_dir():
        return None
    current = directory
    while current != current.parent:
        info = current.stat()
        writable = info.st_mode & 0o022
        protected_store = current == Path("/nix/store") and info.st_mode & stat.S_ISVTX
        if info.st_uid != 0 or writable and not protected_store:
            return None
        current = current.parent
    return directory


def trusted_path(path: str) -> str:
    trusted = (
        resolved
        for item in path.split(os.pathsep)
        if item and Path(item).is_absolute()
        if (resolved := trusted_directory(Path(item))) is not None
    )
    return os.pathsep.join(dict.fromkeys(str(directory) for directory in trusted))


def trusted_executable(name: str, path: str) -> str:
    candidate = shutil.which(name, path=trusted_path(path))
    if candidate is None:
        raise RuntimeError(f"trusted {name} executable not found")
    executable = Path(candidate).resolve()
    if trusted_directory(executable.parent) is None:
        raise RuntimeError(f"refusing {name} executable outside trusted directories")
    info = executable.stat()
    if info.st_uid != 0 or info.st_mode & 0o022 or not os.access(executable, os.X_OK):
        raise RuntimeError(f"refusing untrusted {name} executable")
    return str(executable)


@dataclass(frozen=True)
class PinnedExecutable:
    path: Path
    version: str
    commit: str
    distribution_sha256: str


@dataclass(frozen=True)
class WorkloadNamespace:
    init_pidfd: int
    namespace_fd: int

    def close(self) -> None:
        os.close(self.init_pidfd)
        os.close(self.namespace_fd)


class WorkloadCleanupError(RuntimeError):
    pass


@dataclass
class LifecycleContext:
    root: Path
    session: str
    executable: PinnedExecutable
    cleanup_identity: str
    test_environment: dict[str, str]
    start_attempted: bool = False
    server_started: bool = False

    def environment(self) -> dict[str, str]:
        env = {
            "PATH": trusted_path(os.environ.get("PATH", "/usr/bin:/bin")),
            "LANG": "C.UTF-8",
            "HOME": str(self.root / "home"),
            "XDG_RUNTIME_DIR": str(self.root / "run"),
            "XDG_STATE_HOME": str(self.root / "state"),
            "XDG_CONFIG_HOME": str(self.root / "config"),
            "XDG_CACHE_HOME": str(self.root / "cache"),
            "XDG_DATA_HOME": str(self.root / "data"),
            "GRADLE_USER_HOME": str(self.root / "gradle-home"),
            "HC_SESSION": self.session,
            "HERDR_CORE_EXECUTABLE": str(self.executable.path),
        }
        env.update(self.test_environment)
        return env


def lock_value(key: str) -> str:
    match = re.search(rf"^\s+{re.escape(key)}:\s*([^\s#]+)", LOCK.read_text(), re.MULTILINE)
    if match is None:
        raise RuntimeError(f"missing {key} in upstream.lock")
    return match.group(1)


def pin() -> tuple[str, str, str, str]:
    tag = lock_value("tag")
    commit = lock_value("commit")
    asset_url = lock_value("official_linux_x86_64_asset")
    archive_hash = lock_value("official_linux_x86_64_sha256")
    if tag != "v0.1.23" or commit != "d21484342a1431b018f41e753b328ad049983649":
        raise RuntimeError("upstream.lock does not identify the expected Core pin")
    return tag.removeprefix("v"), commit, asset_url, archive_hash


def digest(path: Path) -> str:
    hasher = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            hasher.update(block)
    return hasher.hexdigest()


def download_pinned(root: Path, asset_url: str, expected_hash: str) -> Path:
    archive = root / "herdr-core.tar.gz"
    try:
        response = subprocess.run(
            [
                trusted_executable("curl", os.environ.get("PATH", "/usr/bin:/bin")),
                "--disable", "--fail", "--location", "--silent", "--show-error",
                "--connect-timeout", "5", "--max-time", "15", "--output", str(archive), asset_url,
            ],
            env={"PATH": trusted_path(os.environ.get("PATH", "/usr/bin:/bin")), "LANG": "C.UTF-8"},
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            timeout=20,
            check=False,
        )
    except subprocess.TimeoutExpired as error:
        raise RuntimeError("official Core download exceeded its 20-second deadline") from error
    if response.returncode != 0:
        raise RuntimeError("official Core download failed: " + response.stderr.strip())
    if digest(archive) != expected_hash:
        raise RuntimeError("official Core distribution SHA-256 mismatch")
    with tarfile.open(archive, "r:gz") as package:
        members = package.getmembers()
        if any(Path(item.name).is_absolute() or ".." in Path(item.name).parts for item in members):
            raise RuntimeError("unsafe path in official Core archive")
        package.extractall(root, members=members)
    binary = root / "herdr-core"
    if not binary.is_file():
        raise RuntimeError("official Core archive did not contain herdr-core")
    binary.chmod(binary.stat().st_mode | 0o100)
    return binary.resolve()


def run(context: LifecycleContext, arguments: list[str], timeout: float, input_text: str | None = None):
    try:
        return subprocess.run(
            [str(context.executable.path), *arguments],
            env=context.environment(),
            input=input_text,
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            timeout=timeout,
            check=False,
        )
    except subprocess.TimeoutExpired as error:
        raise RuntimeError(f"command deadline exceeded ({timeout:g}s): {' '.join(arguments)}") from error


WORKLOAD_BOOTSTRAP = """import array, os, socket, sys
channel = socket.socket(fileno=int(sys.argv[1]))
init_pidfd = os.pidfd_open(os.getpid())
namespace_fd = os.open('/proc/self/ns/pid', os.O_RDONLY | os.O_CLOEXEC)
channel.sendmsg([b'R'], [(socket.SOL_SOCKET, socket.SCM_RIGHTS, array.array('i', [init_pidfd, namespace_fd]))])
if channel.recv(1) != b'G':
    raise SystemExit('workload supervisor did not release the namespace init')
os.close(init_pidfd)
os.close(namespace_fd)
channel.close()
os.execvpe(sys.argv[2], sys.argv[2:], os.environ)
"""


def receive_workload_namespace(channel: socket.socket) -> WorkloadNamespace:
    message, ancillary, flags, _ = channel.recvmsg(1, socket.CMSG_SPACE(2 * array.array("i").itemsize))
    if message != b"R" or flags & socket.MSG_CTRUNC:
        raise RuntimeError("workload namespace bootstrap failed before readiness")
    received = array.array("i")
    for level, kind, data in ancillary:
        if level == socket.SOL_SOCKET and kind == socket.SCM_RIGHTS:
            received.frombytes(data[: len(data) - len(data) % received.itemsize])
    if len(received) != 2:
        for fd in received:
            os.close(fd)
        raise RuntimeError("workload namespace bootstrap sent invalid process handles")
    namespace = WorkloadNamespace(received[0], received[1])
    if os.fstat(namespace.namespace_fd).st_ino == os.stat("/proc/self/ns/pid").st_ino:
        namespace.close()
        raise RuntimeError("workload did not enter a private PID namespace")
    channel.sendall(b"G")
    return namespace


def namespace_has_processes(namespace_fd: int) -> bool:
    inode = os.fstat(namespace_fd).st_ino
    for entry in Path("/proc").iterdir():
        if not entry.name.isdecimal():
            continue
        try:
            if (entry / "ns/pid").stat().st_ino == inode:
                return True
        except (FileNotFoundError, PermissionError, ProcessLookupError):
            continue
    return False


def wait_for_namespace_exit(namespace_fd: int, timeout: float) -> None:
    deadline = time.monotonic() + timeout
    empty_scans = 0
    while time.monotonic() < deadline:
        if namespace_has_processes(namespace_fd):
            empty_scans = 0
        else:
            empty_scans += 1
            if empty_scans == 2:
                return
        time.sleep(0.01)
    raise WorkloadCleanupError("workload PID namespace still has processes after its init exited")


def kill_workload_group(process: subprocess.Popen) -> None:
    try:
        os.killpg(process.pid, signal.SIGKILL)
    except ProcessLookupError:
        pass


def stop_workload(process: subprocess.Popen, namespace: WorkloadNamespace) -> None:
    try:
        signal.pidfd_send_signal(namespace.init_pidfd, signal.SIGKILL)
    except ProcessLookupError:
        pass
    try:
        process.wait(timeout=5)
    except subprocess.TimeoutExpired as error:
        kill_workload_group(process)
        try:
            process.wait(timeout=1)
        except subprocess.TimeoutExpired as cleanup_error:
            raise WorkloadCleanupError("unshare supervisor did not reap the workload namespace init") from cleanup_error
    if not wait_process_exit(namespace.init_pidfd, 0):
        raise WorkloadCleanupError("workload namespace init did not exit")
    wait_for_namespace_exit(namespace.namespace_fd, 5)


def run_workload(context: LifecycleContext, command: list[str], timeout: float):
    deadline = time.monotonic() + timeout
    environment = context.environment()
    environment["HERDR_BUILD03_WORKLOAD_ID"] = secrets.token_hex(16)
    unshare = trusted_executable("unshare", environment["PATH"])
    with (
        tempfile.TemporaryFile(mode="w+t", encoding="utf-8") as stdout,
        tempfile.TemporaryFile(mode="w+t", encoding="utf-8") as stderr,
    ):
        supervisor_channel, init_channel = socket.socketpair()
        process = None
        try:
            contained_command = [
                unshare,
                "--user",
                "--map-root-user",
                "--pid",
                "--fork",
                "--mount-proc",
                "--kill-child=KILL",
                "--",
                sys.executable,
                "-c",
                WORKLOAD_BOOTSTRAP,
                str(init_channel.fileno()),
                *command,
            ]
            process = subprocess.Popen(
                contained_command,
                cwd=REPO,
                env=environment,
                stdout=stdout,
                stderr=stderr,
                pass_fds=(init_channel.fileno(),),
                start_new_session=True,
            )
            init_channel.close()
            supervisor_channel.settimeout(max(0, deadline - time.monotonic()))
            try:
                namespace = receive_workload_namespace(supervisor_channel)
            except (OSError, RuntimeError) as error:
                kill_workload_group(process)
                process.wait(timeout=2)
                raise RuntimeError(f"could not establish workload PID namespace: {error}") from error
            try:
                try:
                    process.wait(timeout=max(0, deadline - time.monotonic()))
                except subprocess.TimeoutExpired as error:
                    stop_workload(process, namespace)
                    raise RuntimeError(f"workload deadline exceeded ({timeout:g}s): {' '.join(command)}") from error
                except BaseException:
                    stop_workload(process, namespace)
                    raise
                if not wait_process_exit(namespace.init_pidfd, 0):
                    raise WorkloadCleanupError("unshare supervisor exited before namespace init")
                wait_for_namespace_exit(namespace.namespace_fd, 5)
            finally:
                namespace.close()
            stdout.seek(0)
            stderr.seek(0)
            return subprocess.CompletedProcess(command, process.returncode, stdout.read(), stderr.read())
        finally:
            supervisor_channel.close()
            init_channel.close()


def valid_hello(context: LifecycleContext, timeout: float) -> bool:
    request = json.dumps({"jsonrpc": "2.0", "id": 1, "method": "hello", "params": {}}) + "\n"
    try:
        response = run(context, ["connect"], timeout, request)
        if response.returncode != 0:
            return False
        reply = json.loads(response.stdout.splitlines()[0])
        result = reply["result"]
        return (
            reply.get("jsonrpc") == "2.0"
            and reply.get("id") == 1
            and isinstance(result, dict)
            and result.get("version") == context.executable.version
            and result.get("generation") == 1
        )
    except (RuntimeError, IndexError, KeyError, json.JSONDecodeError, TypeError):
        return False


def server_status_pid(observer: LifecycleContext, timeout: float) -> int:
    request = json.dumps({"jsonrpc": "2.0", "id": 2, "method": "server.status", "params": {}}) + "\n"
    response = run(observer, ["connect"], timeout, request)
    if response.returncode != 0:
        raise RuntimeError("independent server.status request failed: " + response.stderr.strip())
    try:
        reply = json.loads(response.stdout.splitlines()[0])
        pid = reply["result"]["pid"]
        if reply.get("jsonrpc") != "2.0" or reply.get("id") != 2 or isinstance(pid, bool) or not isinstance(pid, int) or pid <= 0:
            raise ValueError("invalid status result")
        return pid
    except (IndexError, KeyError, json.JSONDecodeError, TypeError, ValueError) as error:
        raise RuntimeError("independent server.status returned no valid PID") from error


def wait_process_exit(pidfd: int, timeout: float) -> bool:
    with selectors.DefaultSelector() as selector:
        selector.register(pidfd, selectors.EVENT_READ)
        return selector.select(timeout) != []


def wait_ready(context: LifecycleContext, timeout: float) -> None:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        remaining = deadline - time.monotonic()
        if valid_hello(context, min(1.0, remaining)):
            return
        time.sleep(min(0.05, max(0, deadline - time.monotonic())))
    raise RuntimeError("Core readiness deadline exceeded")


def make_context(root: Path, executable: PinnedExecutable, test_mode: bool) -> LifecycleContext:
    for directory in ("home", "run", "state", "config", "cache", "data", "gradle-home"):
        (root / directory).mkdir(mode=0o700)
    session = "build03-" + os.urandom(16).hex()
    test_environment = {}
    if test_mode:
        for name in ("FAKE_LOG", "FAKE_PID", "FAKE_UNRELATED_LOG", "FAKE_READY", "FAKE_VERSION", "FAKE_START_FAIL", "FAKE_STOP_FAIL"):
            if name in os.environ:
                test_environment[name] = os.environ[name]
        if "FAKE_PID" not in test_environment and "FAKE_LOG" in test_environment:
            test_environment["FAKE_PID"] = test_environment["FAKE_LOG"] + ".pid"
    identity = f"HC_SESSION={session}; HOME={root / 'home'}; XDG_RUNTIME_DIR={root / 'run'}"
    return LifecycleContext(root, session, executable, identity, test_environment)


def main(argv=None, *, _test_binary=None) -> int:
    signal.signal(signal.SIGTERM, lambda *_: (_ for _ in ()).throw(KeyboardInterrupt()))
    parser = argparse.ArgumentParser(description="Run a bounded workload with isolated pinned Herdr Core v0.1.23")
    parser.add_argument("--ready-timeout", type=float, default=15)
    parser.add_argument("--command-timeout", type=float, default=60)
    parser.add_argument("--workload-command", nargs=argparse.REMAINDER)
    parser.add_argument("command", nargs=argparse.REMAINDER)
    options = parser.parse_args(argv)
    command = options.command[1:] if options.command[:1] == ["--"] else options.command
    workload_command = options.workload_command
    if workload_command is not None:
        workload_command = workload_command[1:] if workload_command[:1] == ["--"] else workload_command
        if command or not workload_command:
            parser.error("provide exactly one workload command after --workload-command")
    elif not command:
        parser.error("provide a Core workload command after --")
    if not math.isfinite(options.ready_timeout) or not math.isfinite(options.command_timeout) or options.ready_timeout <= 0 or options.command_timeout <= 0:
        parser.error("deadlines must be finite and positive")

    version, commit, asset_url, archive_hash = pin()
    root = Path(tempfile.mkdtemp(prefix="herdr-build-03-"))
    root.chmod(0o700)
    context = None
    status = 1
    preserve_root = False
    server_pidfd = None
    try:
        binary = Path(_test_binary).resolve() if _test_binary else download_pinned(root, asset_url, archive_hash)
        if not binary.is_file():
            raise RuntimeError(f"Core executable not found: {binary}")
        placeholder = PinnedExecutable(binary, version, commit, archive_hash)
        context = make_context(root, placeholder, _test_binary is not None)
        version_result = run(context, ["--version"], 5)
        if version_result.returncode != 0 or version_result.stdout.strip() != f"hc {version}":
            raise RuntimeError(f"Core executable does not report pinned hc {version}")
        context.executable = PinnedExecutable(binary, version, commit, archive_hash)
        context.start_attempted = True
        started = run(context, ["server", "start"], 10)
        if started.returncode != 0:
            raise RuntimeError("pinned Core server start failed: " + started.stderr.strip())
        context.server_started = True
        wait_ready(context, options.ready_timeout)
        if not hasattr(os, "pidfd_open"):
            raise RuntimeError("Linux pidfd support is required to verify Core shutdown")
        server_pid = server_status_pid(context, min(5, options.ready_timeout))
        print(f"observing server.status PID {server_pid}", file=sys.stderr)
        try:
            server_pidfd = os.pidfd_open(server_pid)
        except ProcessLookupError as error:
            raise RuntimeError("server.status PID exited before it could be observed") from error
        if wait_process_exit(server_pidfd, 0):
            raise RuntimeError("server.status PID exited before shutdown was requested")
        if server_status_pid(context, min(5, options.ready_timeout)) != server_pid:
            raise RuntimeError("server.status PID changed while establishing pidfd identity")
        result = (
            run_workload(context, workload_command, options.command_timeout)
            if workload_command is not None
            else run(context, command, options.command_timeout)
        )
        sys.stdout.write(result.stdout)
        sys.stderr.write(result.stderr)
        status = result.returncode
    except KeyboardInterrupt:
        status = 130
        print("interrupted", file=sys.stderr)
    except WorkloadCleanupError as error:
        status = 1
        preserve_root = True
        print(f"workload cleanup failed; Core shutdown deferred; diagnostics preserved at {root}: {error}", file=sys.stderr)
    except Exception as error:
        print(str(error), file=sys.stderr)
        status = 1
    finally:
        if context is not None and context.start_attempted and not preserve_root:
            try:
                stopped = run(context, ["server", "stop"], 5)
                if stopped.returncode != 0:
                    raise RuntimeError(stopped.stderr.strip() or "server stop returned nonzero")
                if context.server_started:
                    if server_pidfd is None:
                        raise RuntimeError("server stop returned success but no server.status PID was observed")
                    if not wait_process_exit(server_pidfd, 5):
                        raise RuntimeError("server stop returned success but the observed Core PID is still alive")
                    print("server.status PID exited after server stop", file=sys.stderr)
            except Exception as error:
                preserve_root = True
                status = 1
                print(f"cleanup failed for {context.cleanup_identity}; diagnostics preserved at {root}: {error}", file=sys.stderr)
        if server_pidfd is not None:
            os.close(server_pidfd)
        if not preserve_root:
            shutil.rmtree(root)
    return status


if __name__ == "__main__":
    raise SystemExit(main())
