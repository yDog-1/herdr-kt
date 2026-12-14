#!/usr/bin/env python3
"""Check only designated synthetic SSH canaries in a supplied JUnit XML tree."""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

CLASS = 'jp.ydog.herdr.kt.transport.ssh.SshExecTransportTest'
REQUIRED = {
    'rejectsAWrongPasswordWithoutLeakingCredentials[jvm]',
    'passwordAuthenticationDoesNotExposeCredentialsInJschLogsOrExceptions[jvm]',
    'authenticatesWithAnEncryptedKeyFileAndHidesThePassphrase[jvm]',
    'publicKeyConnectionDoesNotPersistCredentialsInKnownHosts[jvm]',
}
DIAGNOSTICS_CLASS = 'jp.ydog.herdr.kt.transport.ssh.SshPasswordDiagnosticsTest'
DIAGNOSTICS_TEST = 'successfulPasswordKeepsCredentialsAndTrafficOutOfDiagnosticsAndPersistsOnlyThePublicHostKey[jvm]'
# These are literal synthetic test inputs, not user credentials.
MARKERS = (
    'correct-horse-battery-42',
    'wrong-password-canary-8c1',
    'key-passphrase-canary-5d2',
    'wrong-passphrase-canary-1a7',
    'synthetic-password-success-4b21',
    'synthetic-exec-traffic-90d3',
    'synthetic-key-path-a913',
    'synthetic-unauthorized-key-path-7d4e',
    'synthetic-invalid-key-path-0b97',
    'synthetic-missing-key-path-707d',
    'synthetic-invalid-key-material-9f3d',
    'synthetic-key-passphrase-838c',
    'synthetic-key-wrong-passphrase-46e2',
)


def check(root):
    if not root.is_dir() or root.is_symlink():
        return False
    reports = sorted(root.rglob('*.xml'))
    if not reports:
        return False
    passed = set()
    for report in reports:
        if report.is_symlink() or not report.is_file():
            return False
        raw = report.read_bytes()
        if b'<!DOCTYPE' in raw.upper():
            return False
        tree = ET.fromstring(raw)
        # Inspect both the encoded artifact and decoded XML text/attributes.
        if any(marker.encode() in raw for marker in MARKERS):
            return False
        for element in tree.iter():
            values = (element.text or '', element.tail or '', *element.attrib.values())
            if any(marker in value for marker in MARKERS for value in values):
                return False
            identity = (element.get('classname'), element.get('name'))
            required = {(CLASS, name) for name in REQUIRED} | {(DIAGNOSTICS_CLASS, DIAGNOSTICS_TEST)}
            if element.tag == 'testcase' and identity in required:
                if any(child.tag in {'failure', 'error', 'skipped'} for child in element):
                    return False
                passed.add(identity)
    return passed == required


def main():
    try:
        ok = len(sys.argv) == 2 and check(Path(sys.argv[1]))
    except (OSError, ET.ParseError, ValueError):
        ok = False
    print('synthetic SSH XML guard: ' + ('pass' if ok else 'fail'))
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
