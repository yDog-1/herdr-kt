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
# These are literal synthetic inputs from SshExecTransportTest, not user credentials.
MARKERS = (
    'correct-horse-battery-42',
    'wrong-password-canary-8c1',
    'key-passphrase-canary-5d2',
    'wrong-passphrase-canary-1a7',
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
            if element.tag == 'testcase' and element.get('classname') == CLASS and element.get('name') in REQUIRED:
                if any(child.tag in {'failure', 'error', 'skipped'} for child in element):
                    return False
                passed.add(element.get('name'))
    return passed == REQUIRED


def main():
    try:
        ok = len(sys.argv) == 2 and check(Path(sys.argv[1]))
    except (OSError, ET.ParseError, ValueError):
        ok = False
    print('synthetic SSH XML guard: ' + ('pass' if ok else 'fail'))
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
