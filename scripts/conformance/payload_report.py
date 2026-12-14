#!/usr/bin/env python3
"""Report S03 typed route and independent payload proof, not real-Core coverage."""

import argparse
import hashlib
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

import yaml
from jsonschema.exceptions import SchemaError, ValidationError

from junit import junit_results, text

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from rpc_codegen import CodegenError, UniqueKeyLoader, reject_nonstandard_json_constant, unique_object
from validate_templates_contract import (
    CONTRACTS, MACHINE_CASES, SCHEMA, STORAGE_METHODS, validate_machine_contract, validate_storage, validate_templates,
    validate_terminal_query,
)

ROOT = Path(__file__).resolve().parents[2]
INPUT_ERRORS = (OSError, ValueError, KeyError, TypeError, RecursionError, CodegenError)


def check_templates(document, fixture, scope):
    return validate_templates(document, fixture, require_empty=scope == 'full')


def storage_validator(method):
    return lambda document, fixture, _: validate_storage(document, method, fixture)


def machine_validator(method):
    return lambda document, fixture, _: validate_machine_contract(document, method, fixture)


VALIDATORS = {
    'templates.list': ('templates-list.json', check_templates),
    'terminal.get': ('terminal-query.json', lambda document, fixture, _: validate_terminal_query(document, 'terminal.get', fixture)),
    'terminal.list': ('terminal-query.json', lambda document, fixture, _: validate_terminal_query(document, 'terminal.list', fixture)),
    **{method: ('storage-rpc.json', storage_validator(method)) for method in STORAGE_METHODS},
    **{method: ('machine-rpc.json', machine_validator(method)) for method in MACHINE_CASES},
}


def read_json(raw):
    return json.loads(raw, object_pairs_hook=unique_object, parse_constant=reject_nonstandard_json_constant)


def load_schema():
    lock = yaml.load((ROOT / 'upstream.lock').read_text(encoding='utf-8'), Loader=UniqueKeyLoader)
    commit = lock['core']['commit']
    if not re.fullmatch(r'[0-9a-f]{40}', commit):
        raise ValueError('invalid pinned Core commit')
    raw = SCHEMA.read_bytes()
    digest = hashlib.sha256(raw).hexdigest()
    if digest != lock['core']['schema']['sha256']:
        raise ValueError('schema SHA-256 mismatch with upstream.lock')
    document = read_json(raw)
    methods = [method['name'] for method in document['methods']]
    if not methods or not all(text(name) for name in methods) or len(set(methods)) != len(methods):
        raise ValueError('empty, invalid or duplicate schema methods')
    return commit, digest, document, sorted(methods)


def load_mapping(digest, methods):
    mapping = read_json(Path(__file__).with_name('payload-evidence.json').read_bytes())
    if not isinstance(mapping, dict) or mapping.keys() != {'schema_sha256', 'methods'}:
        raise ValueError('invalid payload evidence mapping')
    if mapping['schema_sha256'] != digest:
        raise ValueError('payload evidence was not reviewed against the pinned schema SHA-256')
    entries = mapping['methods']
    if not isinstance(entries, dict):
        raise ValueError('payload evidence methods must be an object')
    for method, entry in entries.items():
        if method not in methods:
            raise ValueError(f'unknown payload evidence method: {method}')
        if method not in VALIDATORS:
            raise ValueError(f'no independent payload validator for {method}')
        if not isinstance(entry, dict) or entry.keys() != {'scope', 'fixture_sha256', 'tests'}:
            raise ValueError(f'invalid payload evidence entry: {method}')
        if entry['scope'] not in ('full', 'partial') or not re.fullmatch(r'[0-9a-f]{64}', entry['fixture_sha256']):
            raise ValueError(f'invalid scope or fixture SHA-256 for {method}')
        tests = entry['tests']
        if not isinstance(tests, list) or not tests:
            raise ValueError(f'expected explicit test IDs for {method}')
        ids = set()
        for test in tests:
            if not isinstance(test, dict) or test.keys() != {'class', 'test'} or not all(map(text, test.values())):
                raise ValueError(f'invalid test ID for {method}')
            identifier = (test['class'], test['test'])
            if identifier in ids:
                raise ValueError(f'duplicate test ID for {method}: {identifier}')
            ids.add(identifier)
    return entries


def contract_proof(document, method, entry):
    filename, validate = VALIDATORS[method]
    path = CONTRACTS / filename
    proof = {'fixture': path.relative_to(ROOT).as_posix(),
             'reviewed_fixture_sha256': entry['fixture_sha256'], 'fixture_sha256': None}
    try:
        raw = path.read_bytes()
        proof['fixture_sha256'] = hashlib.sha256(raw).hexdigest()
        if proof['fixture_sha256'] != entry['fixture_sha256']:
            raise ValueError('fixture SHA-256 mismatch with reviewed evidence')
        result = validate(document, read_json(raw), entry['scope'])
    except (SchemaError, ValidationError) as error:
        return dict(proof, status='failed', error=error.message)
    except INPUT_ERRORS as error:
        return dict(proof, status='failed', error=str(error))
    return dict(proof, status='passed', result=result)


def report(results_path):
    output = {'suite': 'jvmTest', 'methods': {}}
    try:
        commit, digest, document, methods = load_schema()
        rows = {name: {'status': 'unmapped', 'tests': []} for name in methods}
        output.update(core_commit=commit, schema_sha256=digest, methods=rows)
        entries = load_mapping(digest, rows)
    except (*INPUT_ERRORS, yaml.YAMLError) as error:
        return dict(output, error=str(error)), 2

    results = {}
    try:
        if any(results_path.glob('*.xml')):
            results = junit_results(results_path)
    except (OSError, ValueError, ET.ParseError) as error:
        output['error'] = str(error)
    for method, entry in entries.items():
        tests = [dict(test, status=results.get((test['class'], test['test']), 'missing'))
                 for test in entry['tests']]
        contract = contract_proof(document, method, entry)
        status = 'incomplete'
        if contract['status'] == 'passed' and all(test['status'] == 'passed' for test in tests):
            status = 'passed' if entry['scope'] == 'full' else 'partial'
        rows[method] = dict(status=status, scope=entry['scope'], tests=tests, contract=contract)
    if 'error' in output:
        return output, 2
    return output, int(any(row['status'] != 'passed' for row in rows.values()))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--results', type=Path, required=True, help='directory of fresh jvmTest JUnit XML')
    args = parser.parse_args()
    output, code = report(args.results)
    print(json.dumps(output, indent=2))
    return code


if __name__ == '__main__':
    sys.exit(main())
