import os
import subprocess
import time
from pathlib import Path

identity = os.environ["HERDR_BUILD03_WORKLOAD_ID"]
root = Path(".audit/task-01-codecs")
(root / "timeout-workload-id").write_text(identity)
process = subprocess.Popen(
    ["./gradlew", "--no-daemon", "--rerun-tasks", "jvmTest", "--tests", "dev.herdr.sdk.protocol.JsonLineCodecCoreInteropTest"],
    stdout=subprocess.DEVNULL,
    stderr=subprocess.DEVNULL,
)
deadline = time.monotonic() + 6.5
observed = set()
while time.monotonic() < deadline and process.poll() is None and not observed:
    for entry in Path("/proc").iterdir():
        if not entry.name.isdecimal():
            continue
        try:
            environment = (entry / "environ").read_bytes().split(b"\0")
            if f"HERDR_BUILD03_WORKLOAD_ID={identity}".encode() not in environment:
                continue
            command = (entry / "cmdline").read_bytes().replace(b"\0", b" ").decode(errors="replace")
        except (FileNotFoundError, PermissionError, ProcessLookupError):
            continue
        for name in ("org.gradle.launcher.daemon.bootstrap.GradleDaemon", "org.jetbrains.kotlin.daemon.KotlinCompileDaemon"):
            if name in command:
                observed.add(name)
    if not observed:
        time.sleep(0.05)
(root / "timeout-daemon-observation.log").write_text("\n".join(sorted(observed)) or "no tagged Gradle/Kotlin daemon observed before timeout")
process.wait()
