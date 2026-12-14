#!/usr/bin/env python3
"""Reconcile reviewed RPC assertions with JUnit results."""
import argparse
import hashlib
import json
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PIN = 'bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8'
CORE = 'd21484342a1431b018f41e753b328ad049983649'


def report(schema_path, digest, mapping_path, results_path):
    raw = schema_path.read_bytes()
    if hashlib.sha256(raw).hexdigest() != digest:
        raise ValueError('schema SHA-256 mismatch')
    schema = json.loads(raw)
    methods = [item['name'] for item in schema['methods']]
    if not methods or any(not isinstance(x, str) or not x for x in methods) or len(set(methods)) != len(methods):
        raise ValueError('empty, invalid or duplicate schema methods')
    mapping = json.loads(mapping_path.read_text())
    if not isinstance(mapping, list):
        raise ValueError('mapping must be a list')
    rows = {name: [] for name in methods}
    seen = set()
    for entry in mapping:
        if set(entry) != {'method', 'class', 'test', 'scope', 'assertion'} or any(not isinstance(v, str) or not v.strip() for v in entry.values()):
            raise ValueError('invalid mapping entry')
        if entry['method'] not in rows or entry['scope'] not in ('partial', 'full'):
            raise ValueError('unknown method or invalid scope: ' + entry['method'])
        key = (entry['method'], entry['class'], entry['test'])
        if key in seen:
            raise ValueError('duplicate mapping: ' + repr(key))
        seen.add(key)
        rows[entry['method']].append(entry)
    files = sorted(results_path.glob('*.xml'))
    if not files:
        raise ValueError('no JUnit XML files')
    results = {}
    for path in files:
        root = ET.parse(path).getroot()
        if root.tag not in ('testsuite', 'testsuites'):
            raise ValueError('invalid JUnit root: ' + str(path))
        for case in root.iter('testcase'):
            key = (case.attrib['classname'], case.attrib['name'])
            if not all(key) or key in results:
                raise ValueError('invalid or duplicate JUnit identity: ' + repr(key))
            outcomes = [child.tag for child in case if child.tag in ('failure', 'error', 'skipped')]
            if len(outcomes) > 1:
                raise ValueError('multiple JUnit outcomes: ' + repr(key))
            results[key] = 'failed' if outcomes and outcomes[0] in ('failure', 'error') else outcomes[0] if outcomes else 'passed'
    output = {'core_commit': CORE, 'schema_sha256': digest, 'methods': {}, 'passed': [], 'partial': [], 'unmapped': []}
    for method in sorted(rows):
        evidence = [dict(entry, result=results.get((entry['class'], entry['test']), 'missing')) for entry in rows[method]]
        if not evidence:
            status = 'unmapped'
        elif any(e['result'] != 'passed' for e in evidence):
            status = 'incomplete'
        elif any(e['scope'] == 'partial' for e in evidence):
            status = 'partial'
        else:
            status = 'passed'
        output['methods'][method] = {'status': status, 'evidence': evidence}
        if status in ('passed', 'partial', 'unmapped'):
            output[status].append(method)
    return output


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--schema', type=Path, default=ROOT / 'schema/hc.openrpc.json')
    parser.add_argument('--schema-sha256', default=PIN)
    parser.add_argument('--mapping', type=Path, default=ROOT / 'scripts/conformance/rpc-evidence.json')
    parser.add_argument('--results', type=Path, required=True)
    args = parser.parse_args()
    try:
        output = report(args.schema, args.schema_sha256, args.mapping, args.results)
        print(json.dumps(output, indent=2))
        return int(any(row['status'] != 'passed' for row in output['methods'].values()))
    except (OSError, ValueError, KeyError, TypeError, ET.ParseError) as error:
        print('report error: ' + str(error), file=sys.stderr)
        return 2


if __name__ == '__main__':
    sys.exit(main())
