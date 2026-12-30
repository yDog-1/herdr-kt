#!/usr/bin/env python3
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

def required_identities(manifest):
    required = [tuple(line.split('\t')) for line in manifest.read_text().splitlines()]
    if not required or any(len(pair) != 2 or not all(pair) for pair in required) or len(required) != len(set(required)):
        raise ValueError('invalid or duplicate required test identity in manifest')
    return set(required)


def main(directory):
    required = required_identities(Path(__file__).with_name('jvm_core_required.tsv'))
    seen = set()
    for path in directory.glob('TEST-*.xml'):
        cases = ET.parse(path).getroot().findall('testcase')
        if not cases or any(case.find(tag) is not None for case in cases for tag in ('skipped', 'failure', 'error')):
            raise ValueError(f'empty, skipped, or failed report: {path}')
        for case in cases:
            identity = (case.get('classname'), case.get('name'))
            if not all(identity) or identity in seen:
                raise ValueError(f'missing or duplicate test identity: {identity}')
            seen.add(identity)
    missing_cases = required - seen
    if missing_cases:
        raise ValueError(f'missing required test identities: {sorted(missing_cases)}')
    print('All required jvmCoreTest reports passed')


if __name__ == '__main__':
    try:
        if len(sys.argv) != 2:
            raise ValueError('usage: jvm_core_gate.py report-directory')
        main(Path(sys.argv[1]))
    except (OSError, ET.ParseError, ValueError) as error:
        raise SystemExit(f'jvmCoreTest report invalid: {error}')
