#!/usr/bin/env python3
"""Run all conformance reporters and retain their unmodified JSON evidence."""
import argparse
import csv
import hashlib
import json
import re
import subprocess
import sys
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError('duplicate JSON key: ' + key)
        result[key] = value
    return result


def pins(root):
    lock = (root / 'upstream.lock').read_text()
    def match(pattern):
        matches = re.findall(pattern, lock, re.MULTILINE)
        if len(matches) != 1:
            raise ValueError('missing or ambiguous upstream pin')
        return matches[0]
    core = match(r'^  commit: ([0-9a-f]{40})$') if lock.count('\n  commit: ') == 1 else match(r'^core:\n(?:.*\n)*?  commit: ([0-9a-f]{40})$')
    schema = match(r'^  schema:\n(?:    .*\n)*?    sha256: ([0-9a-f]{64})$')
    wire = match(r'^  wire_spec:\n    path: (\S+)\n    sha256: ([0-9a-f]{64})$')
    inventory_path = root / 'docs/inventory/official-tests.tsv'
    inventory = hashlib.sha256(inventory_path.read_bytes()).hexdigest()
    with inventory_path.open(encoding='utf-8', newline='') as stream:
        ids = [row['test_id'] for row in csv.DictReader(stream, delimiter='\t')]
    methods = [method['name'] for method in json.loads((root / 'schema/hc.openrpc.json').read_text())['methods']]
    if not ids or len(set(ids)) != len(ids) or not methods or len(set(methods)) != len(methods):
        raise ValueError('invalid inventory or schema identities')
    return core, schema, wire, inventory, set(ids), set(methods)


def validate(name, data, pin):
    core, schema, wire, inventory, ids, methods = pin
    if not isinstance(data, dict) or 'error' in data:
        raise ValueError('report is not a successful object')
    if name == 'rpc':
        if data['core_commit'] != core or data['schema_sha256'] != schema:
            raise ValueError('RPC provenance mismatch')
        rows = data['methods']
        if not isinstance(rows, dict) or set(rows) != methods:
            raise ValueError('RPC methods do not match schema')
        if data['passed'] != sorted(rows) or data['partial'] != [] or data['unmapped'] != []:
            raise ValueError('contradictory RPC status lists')
        for row in rows.values():
            if row['status'] != 'passed' or not row['evidence'] or any(e['result'] != 'passed' or e['scope'] != 'full' for e in row['evidence']):
                raise ValueError('RPC evidence incomplete')
    elif name == 'wire':
        if data['source'] != {'commit': core, 'path': wire[0], 'sha256': wire[1]}:
            raise ValueError('wire provenance mismatch')
        if data['blockers'] != [] or data['categories'] != dict.fromkeys(('frames', 'events', 'capabilities', 'streams'), True):
            raise ValueError('wire inventory incomplete')
        rows = data['obligations']
        if not isinstance(rows, dict) or not rows:
            raise ValueError('empty wire obligations')
        if {row['category'] for row in rows.values()} != set(data['categories']):
            raise ValueError('wire categories do not match obligations')
        for row in rows.values():
            if row['status'] != 'passed' or not row['evidence'] or any(e['result'] != 'passed' or e['scope'] != 'full' for e in row['evidence']):
                raise ValueError('wire evidence incomplete')
    else:
        if data['inventory_sha256'] != inventory:
            raise ValueError('official inventory provenance mismatch')
        rows = data['cases']
        if not isinstance(rows, dict) or set(rows) != ids:
            raise ValueError('official cases do not match inventory')
        counts = Counter(row['status'] for row in rows.values())
        if not isinstance(data['counts'], dict) or any(type(value) is not int for value in data['counts'].values()) or data['counts'] != dict(counts) or set(counts) - {'passed', 'excluded'}:
            raise ValueError('official counts or statuses incomplete')
        for row in rows.values():
            if row['status'] == 'excluded' and row['class'] != 'C-reviewed':
                raise ValueError('invalid official exclusion')
            if row['status'] == 'passed':
                evidence = row['evidence']
                if evidence['scope'] != 'full' or not evidence['results'] or any(e['result'] != 'passed' for e in evidence['results']):
                    raise ValueError('official evidence incomplete')
    return dict(sorted(Counter(row['status'] for row in rows.values()).items()))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--root', type=Path, default=ROOT)
    parser.add_argument('--core-results', type=Path)
    parser.add_argument('--unit-results', type=Path)
    args = parser.parse_args()
    root = args.root.resolve()
    out = root / 'build/release-conformance'
    out.mkdir(parents=True, exist_ok=True)
    results = args.core_results or root / 'build/test-results/jvmCoreTest'
    wire_results = ['--results', str(results)]
    if args.unit_results is not None:
        wire_results += ['--unit-results', str(args.unit_results)]
    commands = {
        'rpc': ['report.py', '--results', str(results)],
        'wire': ['wire_report.py', *wire_results],
        'official': ['official_report.py', '--inventory', str(root / 'docs/inventory/official-tests.tsv'), '--results', str(results)],
    }
    try:
        pin = pins(root)
        pin_error = None
    except (OSError, ValueError, KeyError, TypeError, csv.Error) as error:
        pin = None
        pin_error = str(error)
    summary = {'status': 'passed', 'reports': {}}
    for name, command in commands.items():
        (out / (name + '.json')).write_text(json.dumps({'error': 'report did not run'}) + '\n')
        counts = {}
        try:
            proc = subprocess.run([sys.executable, str(root / 'scripts/conformance' / command[0]), *command[1:]], cwd=root, capture_output=True, text=True)
            try:
                data = json.loads(proc.stdout, object_pairs_hook=unique_object)
                if not isinstance(data, dict):
                    raise ValueError('report must be an object')
            except (ValueError, TypeError) as error:
                data = {'error': 'invalid report JSON: ' + str(error), 'stderr': proc.stderr}
            (out / (name + '.json')).write_text(json.dumps(data, indent=2) + '\n')
            rows = data.get({'rpc': 'methods', 'wire': 'obligations', 'official': 'cases'}[name])
            if isinstance(rows, dict) and all(isinstance(row, dict) and isinstance(row.get('status'), str) for row in rows.values()):
                counts = dict(sorted(Counter(row['status'] for row in rows.values()).items()))
            if proc.returncode != 0:
                raise ValueError('report exited ' + str(proc.returncode))
            if pin_error:
                raise ValueError(pin_error)
            counts = validate(name, data, pin)
            summary['reports'][name] = {'status': 'passed', 'counts': counts}
        except (OSError, ValueError, KeyError, TypeError, AttributeError) as error:
            summary['status'] = 'incomplete'
            summary['reports'][name] = {'status': 'incomplete', 'error': str(error), 'counts': counts}
    text = json.dumps(summary, indent=2, sort_keys=True)
    (out / 'summary.json').write_text(text + '\n')
    print(text)
    return int(summary['status'] != 'passed')


if __name__ == '__main__':
    sys.exit(main())
