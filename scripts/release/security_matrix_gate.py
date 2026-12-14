#!/usr/bin/env python3
"""Check release security evidence. See security-reliability-matrix.json for scope."""
import argparse
import json
import os
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

MATRIX = Path(__file__).with_name('security-reliability-matrix.json')
JOBS = ('build', 'jvm_core', 'ssh_e2e', 'android')


def verify(matrix, unit, core, needs, sha):
    errors = []
    if not re.fullmatch(r'[0-9a-f]{40}', sha):
        errors.append('candidate SHA must be 40 lowercase hexadecimal characters')
    if not isinstance(needs, dict):
        raise ValueError('RELEASE_NEEDS must be an object')
    for job in JOBS:
        entry = needs.get(job, {})
        if not isinstance(entry, dict) or not isinstance(entry.get('outputs', {}), dict):
            raise ValueError(f'{job}: invalid job result')
        if entry.get('result') != 'success' or entry.get('outputs', {}).get('sha') != sha:
            errors.append(f'{job}: job did not succeed for candidate {sha}')

    reports = {}
    for suite, directory in (('unit', unit), ('core', core)):
        reports[suite] = {}
        for path in sorted(directory.glob('TEST-*.xml')):
            try:
                root = ET.parse(path).getroot()
                if root.tag != 'testsuite':
                    raise ValueError('expected testsuite root')
                cases = root.findall('testcase')
                if not cases:
                    raise ValueError('empty report')
                for case in cases:
                    identity = (case.get('classname'), case.get('name'))
                    if not all(identity):
                        errors.append(f'{suite}: missing test identity in {path}')
                        continue
                    if identity in reports[suite]:
                        errors.append(f'{suite}: duplicate case {identity}')
                    reports[suite][identity] = case
            except (OSError, ET.ParseError, ValueError) as exc:
                errors.append(f'{suite}: invalid report {path}: {exc}')

    requirements = {}
    for requirement in matrix['requirements']:
        requirement_id = requirement['id']
        if not isinstance(requirement_id, str) or not requirement_id or requirement_id in requirements:
            raise ValueError(f'invalid or duplicate requirement id: {requirement_id!r}')
        cases = requirement.get('cases', [])
        composite = requirement.get('composite', [])
        if not isinstance(cases, list) or not isinstance(composite, list):
            raise ValueError(f'{requirement_id}: cases and composite must be lists')
        if not cases and not composite:
            errors.append(f'{requirement_id}: requirement has no cases or composite')
        requirements[requirement_id] = requirement

    required = set()
    for requirement_id, requirement in requirements.items():
        for reference in requirement.get('composite', []):
            if not isinstance(reference, str) or reference not in requirements:
                errors.append(f'{requirement_id}: unknown composite requirement {reference!r}')
            elif not requirements[reference].get('cases'):
                errors.append(f'{requirement_id}: composite requirement {reference!r} has no cases')
        for case in requirement.get('cases', []):
            suite, identity = case['suite'], (case['class'], case['name'])
            key = (suite, *identity)
            if suite not in reports or key in required:
                errors.append(f'invalid or duplicate matrix case {key}')
                continue
            required.add(key)
            result = reports[suite].get(identity)
            if result is None:
                errors.append(f'{requirement_id}: missing {suite} case {identity}')
            else:
                for outcome in ('skipped', 'failure', 'error'):
                    if result.find(outcome) is not None:
                        errors.append(f'{requirement_id}: {outcome} {suite} case {identity}')
    if not required:
        errors.append('matrix contains no required cases')
    errors.extend(f'gap {gap["id"]}: {gap["detail"]}' for gap in matrix['gaps'])
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--unit-xml', type=Path, required=True)
    parser.add_argument('--core-xml', type=Path, required=True)
    args = parser.parse_args()
    try:
        sha = os.environ.get('GITHUB_SHA', '')
        needs = json.loads(os.environ['RELEASE_NEEDS'])
        matrix = json.loads(MATRIX.read_text())
        errors = verify(matrix, args.unit_xml, args.core_xml, needs, sha)
    except (OSError, ValueError, KeyError, TypeError) as exc:
        errors = [f'invalid input: {exc}']
    print(json.dumps({'status': 'incomplete' if errors else 'passed', 'candidate': os.environ.get('GITHUB_SHA'), 'errors': errors}, indent=2))
    return bool(errors)


if __name__ == '__main__':
    sys.exit(main())
