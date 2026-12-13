#!/usr/bin/env python3
"""Run the file transfer tests under the BUILD-03 isolated Core lifecycle.

`run_isolated.py` starts the pinned official Core with a unique `HC_SESSION`, HOME and XDG
directories under a fresh root, a private `GRADLE_USER_HOME`, and a deadline-bounded workload in its
own PID namespace. It shells `server stop` and checks the observed PID exits. This script is the
workload: it runs the chosen JVM tests there and checks each result report for skips and failures.

Usage, from the repository root under `nix develop`:

    python3 .audit/task-04-file-transfer/run_isolated.py --ready-timeout 15 --command-timeout 900 \
        --workload-command python3 .audit/task-04-file-transfer/run_transfer_interop.py

Pass `--tests <gradle filter>` (repeatable) to narrow the run, and `--allow-failures` when the run is
expected to fail (a mutation check).
"""

import argparse
import os
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
REPORTS = REPO / "build" / "test-results" / "jvmTest"
TRANSFER_CLASSES = {
    "dev.herdr.sdk.session.FileTransferTest",
    "dev.herdr.sdk.session.FileTransferCoreInteropTest",
}


def validate_isolated_gradle_home(environment: dict[str, str]) -> None:
    try:
        home = Path(environment["HOME"]).resolve()
        gradle_home = Path(environment["GRADLE_USER_HOME"]).absolute()
    except KeyError as error:
        raise RuntimeError("interop runner requires the BUILD-03 private Gradle home") from error
    root = home.parent
    if (
        home.name != "home"
        or not root.name.startswith("herdr-build-03-")
        or gradle_home != root / "gradle-home"
        or gradle_home.is_symlink()
        or not gradle_home.is_dir()
    ):
        raise RuntimeError("interop runner refuses a Gradle home outside the BUILD-03 fixture")


def summarise(report: Path, allow_failures: bool) -> tuple[int, int, int, int]:
    suite = ET.parse(report).getroot()
    counts = tuple(int(suite.get(name, "-1")) for name in ("tests", "skipped", "failures", "errors"))
    cases = suite.findall("testcase")
    classname = suite.get("name", "")
    if classname not in TRANSFER_CLASSES and "FileTransfer" not in classname:
        raise RuntimeError(f"unexpected report class {classname}")
    if len(cases) != counts[0]:
        raise RuntimeError(f"{report} reports {counts[0]} tests but lists {len(cases)} cases")
    if counts[1] != 0:
        raise RuntimeError(f"{classname}: a mandatory test was skipped: {counts[1]}")
    if not allow_failures and (counts[2] or counts[3]):
        raise RuntimeError(f"{classname}: failures={counts[2]} errors={counts[3]}")
    return counts


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tests", action="append", default=[], help="Gradle --tests filter, repeatable")
    parser.add_argument("--allow-failures", action="store_true", help="expect a failing run, as a mutation does")
    options = parser.parse_args()
    try:
        validate_isolated_gradle_home(dict(os.environ))
    except RuntimeError as error:
        print(str(error), file=sys.stderr)
        return 1
    if not options.tests:
        options.tests = sorted(TRANSFER_CLASSES)
    for report in REPORTS.glob("TEST-*FileTransfer*.xml"):
        report.unlink()
    command = [str(REPO / "gradlew"), "--no-daemon", "--rerun-tasks", "jvmTest", "-PrpcPython=python3"]
    for test in options.tests:
        command += ["--tests", test]
    result = subprocess.run(command, cwd=REPO, check=False)
    reports = sorted(REPORTS.glob("TEST-*FileTransfer*.xml"))
    if not reports:
        print("no file transfer result report was produced", file=sys.stderr)
        return 1
    total = [0, 0, 0, 0]
    for report in reports:
        try:
            counts = summarise(report, options.allow_failures)
        except RuntimeError as error:
            print(str(error), file=sys.stderr)
            return 1
        total = [sum(pair) for pair in zip(total, counts)]
        print(f"{report.name}: tests={counts[0]} skipped={counts[1]} failures={counts[2]} errors={counts[3]}")
    print(
        "file transfer result: "
        f"tests={total[0]} skipped={total[1]} failures={total[2]} errors={total[3]}",
        file=sys.stderr,
    )
    return result.returncode


if __name__ == "__main__":
    raise SystemExit(main())
