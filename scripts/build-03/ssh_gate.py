#!/usr/bin/env python3
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

CLASS = 'jp.ydog.herdr.kt.transport.ssh.SshExecCoreInteropTest'
REQUIRED = {
    'helloAndDiscoverRunThroughTheDedicatedSshServer',
    'framedHelloSwitchesModeThroughTheDedicatedSshServer',
    'rejectsAnUnknownHostKeyWithoutTrustingIt',
    'firstUseRegistersTheKeyAndLaterConnectionsTrustTheFile',
    'rejectsAChangedHostKeyAfterFirstUseUnderEveryPolicy',
    'rejectsKeyAuthenticationFailureWithoutDisclosingTheCredential',
    'cancellingABlockedReadClosesTheTransportWithoutLeakingSessions',
    'cancellingAPendingRpcReturnsPromptlyWithoutClosingTheSession',
    'releasesAPendingRpcWhenTheServerDisconnects',
}
ROOT = Path(__file__).resolve().parents[2]
REPORT = ROOT / 'build/test-results/jvmTest' / f'TEST-{CLASS}.xml'


def verify(path):
    try:
        cases = ET.parse(path).getroot().findall('testcase')
        names = [case.get('name', '').removesuffix('[jvm]') for case in cases]
        if set(names) != REQUIRED or len(names) != len(REQUIRED):
            raise ValueError(f'expected {sorted(REQUIRED)}, got {sorted(names)}')
        if any(case.find(tag) is not None for case in cases for tag in ('skipped', 'failure', 'error')):
            raise ValueError('a case was skipped or failed')
    except (OSError, ET.ParseError, ValueError) as error:
        raise SystemExit(f'SSH E2E report invalid: {error}')
    print('SSH E2E: all required cases passed')


def main():
    if len(sys.argv) == 3 and sys.argv[1] == '--verify-report':
        verify(Path(sys.argv[2]))
        return
    if len(sys.argv) != 1:
        raise SystemExit('usage: ssh_gate.py [--verify-report report.xml]')
    REPORT.unlink(missing_ok=True)
    result = subprocess.run(
        ['./gradlew', 'jvmTest', '--tests', CLASS, '--no-daemon', '--rerun-tasks'],
        cwd=ROOT, check=False,
    )
    if result.returncode:
        raise SystemExit(result.returncode)
    verify(REPORT)


if __name__ == '__main__':
    main()
