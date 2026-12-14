#!/usr/bin/env python3
import os
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
TEST_ID = "jp.ydog.herdr.kt.protocol.JsonLineCodecCoreInteropTest"
TEST_NAMES = {
    "exchangesPlainHelloWithThePinnedCoreUsingTheSdkCodec[jvm]",
    "exchangesFramedTerminalListWithThePinnedCoreUsingTheBinaryCodec[jvm]",
}
REPORT = REPO / "build/test-results/jvmTest/TEST-jp.ydog.herdr.kt.protocol.JsonLineCodecCoreInteropTest.xml"


def validate_report(report: Path) -> tuple[int, int, int, int]:
    if not report.is_file():
        raise RuntimeError(f"targeted JVM test did not produce its result report: {report}")
    try:
        suite = ET.parse(report).getroot()
    except ET.ParseError as error:
        raise RuntimeError(f"targeted JVM test produced invalid XML: {report}") from error
    counts = tuple(int(suite.get(name, "-1")) for name in ("tests", "skipped", "failures", "errors"))
    cases = suite.findall("testcase")
    if (
        counts != (2, 0, 0, 0)
        or len(cases) != 2
        or {case.get("classname") for case in cases} != {TEST_ID}
        or {case.get("name") for case in cases} != TEST_NAMES
    ):
        raise RuntimeError(
            "expected exactly two executed pinned-Core interop tests with no skips or failures; "
            f"got tests/skipped/failures/errors={counts}"
        )
    return counts


def validate_isolated_gradle_home(environment: dict[str, str]) -> Path:
    try:
        home = Path(environment["HOME"]).resolve()
        gradle_home = Path(environment["GRADLE_USER_HOME"]).absolute()
    except KeyError as error:
        raise RuntimeError("interop runner requires the BUILD-03 private Gradle home") from error
    root = home.parent
    expected_gradle_home = root / "gradle-home"
    if (
        home.name != "home"
        or not root.name.startswith("herdr-build-03-")
        or gradle_home != expected_gradle_home
        or gradle_home.is_symlink()
        or not gradle_home.is_dir()
    ):
        raise RuntimeError("interop runner refuses a Gradle home outside the BUILD-03 fixture")
    return gradle_home


def main() -> int:
    try:
        validate_isolated_gradle_home(os.environ)
    except RuntimeError as error:
        print(str(error), file=sys.stderr)
        return 1
    REPORT.unlink(missing_ok=True)
    command = [
        str(REPO / "gradlew"),
        "--no-daemon",
        "--rerun-tasks",
        "jvmTest",
        "--tests",
        TEST_ID,
    ]
    result = subprocess.run(command, cwd=REPO, check=False)
    if result.returncode != 0:
        return result.returncode
    try:
        counts = validate_report(REPORT)
    except RuntimeError as error:
        print(str(error), file=sys.stderr)
        return 1
    print(
        "pinned-Core interop result: "
        f"tests={counts[0]} skipped={counts[1]} failures={counts[2]} errors={counts[3]}",
        file=sys.stderr,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
