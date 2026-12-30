#!/usr/bin/env python3
"""Retain the three pinned-Core reports and fail closed on stable conformance gaps."""
import argparse
import csv
import json
import re
import sys
import xml.etree.ElementTree as ET
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / 'scripts' / name) for name in ('conformance', 'build-03')]

import official_report
import report as rpc_report
import wire_report
from junit import read_suites
from jvm_core_gate import required_identities

STATUS = ('passed', 'incomplete', 'invalid')
INPUT_ERRORS = (OSError, ValueError, KeyError, TypeError, csv.Error, ET.ParseError)


def pin_section(lines, key, indent):
    header = ' ' * indent + key + ':'
    starts = [i for i, line in enumerate(lines) if line.rstrip() == header]
    if len(starts) != 1:
        raise ValueError(f'missing or ambiguous upstream.lock section: {key}')
    section = []
    for line in lines[starts[0] + 1:]:
        if not line.strip() or line.lstrip().startswith('#'):
            continue
        if len(line) - len(line.lstrip()) <= indent:
            break
        section.append(line)
    return section


def pin_value(lines, key, indent, pattern):
    prefix = ' ' * indent + key + ':'
    values = [line[len(prefix):].strip() for line in lines if line.startswith(prefix)]
    if len(values) != 1 or not re.fullmatch(pattern, values[0]):
        raise ValueError(f'missing, ambiguous or invalid upstream.lock value: {key}')
    return values[0]


def pins(root):
    core = pin_section((root / 'upstream.lock').read_text().splitlines(), 'core', 0)
    commit = pin_value(core, 'commit', 2, r'[0-9a-f]{40}')
    schema = pin_section(core, 'schema', 2)
    wire = pin_section(core, 'wire_spec', 2)
    return commit, pin_value(schema, 'sha256', 4, r'[0-9a-f]{64}'), {
        'commit': commit,
        'sha256': pin_value(wire, 'sha256', 4, r'[0-9a-f]{64}'),
        'path': pin_value(wire, 'path', 4, r'\S+'),
    }


def assess(run, rows, passing, *, blocked=False):
    counts = dict(Counter(row['status'] for row in rows.values()))
    code = int(blocked or not rows or bool(counts.keys() - passing))
    return code, run, {'counts': counts}


def run_rpc(root, mapping, results):
    commit, schema, _ = pins(root)
    if (rpc_report.CORE, rpc_report.PIN) != (commit, schema):
        raise ValueError('RPC provenance mismatch')
    data = rpc_report.evaluate(root / 'schema/hc.openrpc.json', schema, mapping / 'rpc-evidence.json', results)
    return assess(data, data['methods'], {'passed'})


def run_wire(root, mapping, results):
    _, _, wire = pins(root)
    manifest = json.loads((mapping / 'wire-evidence.json').read_text(), object_pairs_hook=official_report.unique_object)
    data = wire_report.report(manifest, results)
    if data['source'] != wire:
        raise ValueError('wire provenance mismatch')
    return assess(data, data['obligations'], {'passed'}, blocked=bool(data['blockers']))


def run_official(root, mapping, results):
    data = official_report.evaluate(root / 'docs/inventory/official-tests.tsv', mapping / 'official-evidence.json', results)
    return assess(data, data['cases'], {'passed', 'excluded'})


def write_json(path, data):
    path.write_text(json.dumps(data, indent=2, sort_keys=True) + '\n')


def aggregate(root, directory, out):
    mapping = root / 'scripts/conformance'
    summaries = {}
    results = {}
    xml_error = None
    try:
        if directory.exists() and not directory.is_dir():
            raise ValueError('JUnit results path is not a directory')
        files = sorted(directory.glob('*.xml'))
        if any(not path.name.startswith('TEST-') for path in files):
            raise ValueError('unexpected XML filename (expected Gradle TEST-*.xml)')
        results = read_suites(files, require_cases=True)
    except INPUT_ERRORS as error:
        xml_error = str(error)

    def record(name, run, *, artifact=False):
        try:
            if xml_error is not None:
                raise ValueError(xml_error)
            code, data, details = run()
        except INPUT_ERRORS as error:
            code, data = 2, {'error': str(error)}
            details = data
        if artifact:
            write_json(out / (name + '.json'), data)
        summaries[name] = {'status': STATUS[code], **details}
        return code

    def mandatory():
        required = required_identities(root / 'scripts/build-03/jvm_core_required.tsv')
        nonpassing = [dict(zip(('class', 'test'), key), result=results.get(key, 'missing'))
                      for key in sorted(required | results.keys()) if results.get(key) != 'passed']
        return int(bool(nonpassing)), None, {'nonpassing': nonpassing}

    code = max(record('jvm_core', mandatory),
               record('rpc', lambda: run_rpc(root, mapping, results), artifact=True),
               record('wire', lambda: run_wire(root, mapping, results), artifact=True),
               record('official', lambda: run_official(root, mapping, results), artifact=True))
    return code, {'status': STATUS[code], 'reports': summaries}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=ROOT)
    parser.add_argument('--results', type=Path)
    args = parser.parse_args()
    out = args.root / 'build/release-conformance'
    try:
        out.mkdir(parents=True, exist_ok=True)
        code, summary = aggregate(args.root, args.results or args.root / 'build/test-results/jvmCoreTest', out)
        write_json(out / 'summary.json', summary)
    except OSError as error:
        code, summary = 2, {'status': 'invalid', 'error': str(error)}
    print(json.dumps(summary, indent=2, sort_keys=True))
    return code


if __name__ == '__main__':
    sys.exit(main())
