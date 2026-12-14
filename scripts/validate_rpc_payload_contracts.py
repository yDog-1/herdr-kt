#!/usr/bin/env python3
"""Validate shared RPC fixtures with independent Draft 7 validation.

Run from the repository root with Python 3.10 or newer:
  python -m venv /tmp/herdr-contract-venv
  /tmp/herdr-contract-venv/bin/pip install 'jsonschema==4.26.0'
  /tmp/herdr-contract-venv/bin/python scripts/validate_rpc_payload_contracts.py [fixture-directory]
The dependency is test-only and is not distributed in the SDK. The validation
covers schema shapes, not server behavior or semantic constraints. Integer
format bounds add the pinned Linux x86_64 wire widths to Draft 7 validation;
they are not constraints expressed by JSON Schema's standard formats.
"""

import hashlib
import json
import math
import sys
from decimal import Decimal
from pathlib import Path

from jsonschema import Draft7Validator, FormatChecker, validators as jsonschema_validators
from referencing import Registry, Resource
from referencing.jsonschema import DRAFT7

ROOT = Path(__file__).resolve().parents[1]
SCHEMA = ROOT / "schema/hc.openrpc.json"
CONTRACTS = ROOT / "src/jvmTest/resources/contracts"


def is_integer(checker, value):
    return (isinstance(value, Decimal) and value.is_finite() and value == value.to_integral_value()
            or Draft7Validator.TYPE_CHECKER.is_type(value, 'integer'))


PayloadValidator = jsonschema_validators.extend(
    Draft7Validator, type_checker=Draft7Validator.TYPE_CHECKER.redefine('integer', is_integer))


def reject_constant(value):
    raise ValueError(f'invalid JSON constant: {value}')


def validators(document, name, *, format_checker=None, registry=Registry()):
    methods = [method for method in document["methods"] if method["name"] == name]
    if len(methods) != 1:
        raise ValueError(f"expected exactly one {name} method")
    method = methods[0]
    if method["paramStructure"] != "by-name" or not isinstance(method["params"], list):
        raise ValueError("expected by-name parameters")
    properties = {}
    required = []
    for param in method["params"]:
        key = param["name"]
        if not isinstance(key, str) or key in properties or not isinstance(param["schema"], dict):
            raise ValueError("invalid parameter definition")
        is_required = param.get("required", False)
        if not isinstance(is_required, bool):
            raise ValueError("invalid required flag")
        properties[key] = param["schema"]
        if is_required:
            required.append(key)
    params_schema = {
        "type": "object", "properties": properties, "required": required,
        "additionalProperties": False, "components": document["components"],
    }
    result_schema = {"allOf": [method["result"]["schema"]], "components": document["components"]}
    for schema in (params_schema, result_schema):
        Draft7Validator.check_schema(schema)
    return (PayloadValidator(params_schema, format_checker=format_checker, registry=registry),
            PayloadValidator(result_schema, format_checker=format_checker, registry=registry))


def reject_all(validator, values, label):
    if not isinstance(values, list) or not values:
        raise ValueError(f"{label} must be a nonempty list")
    for index, value in enumerate(values):
        if validator.is_valid(value):
            raise ValueError(f"{label}[{index}] unexpectedly validates")


def validate_templates(document, fixture, *, require_empty=False):
    params, result = validators(document, "templates.list")
    params.validate(fixture["params"])
    result.validate(fixture["validResult"])
    if require_empty or "emptyResult" in fixture:
        empty = fixture["emptyResult"]
        result.validate(empty)
        if empty["templates"] != []:
            raise ValueError("emptyResult must have no templates")
    if require_empty or "invalidParams" in fixture:
        reject_all(params, fixture["invalidParams"], "invalidParams")
    reject_all(result, fixture["invalidResults"], "invalidResults")
    return f"templates.list: params and valid results accepted; {len(fixture['invalidResults'])} invalid results rejected"


TERMINAL_QUERY_CASES = {
    'terminal.get': (
        {'omitted', 'explicitNull', 'caller'},
        {'minimal', 'nulls', 'full'},
    ),
    'terminal.list': (
        {'omitted', 'defaults', 'filtered', 'labelsOnly', 'allOnly'},
        {'minimal', 'full'},
    ),
}


def wire_formats():
    # OpenRPC's integer formats name the Rust wire widths. Draft 7 does not
    # recognize them by default. Core's usize (uint) is 64-bit on pinned Linux x86_64.
    checker = FormatChecker()
    for name, minimum, maximum in (
        ('uint', 0, (1 << 64) - 1),
        ('uint64', 0, (1 << 64) - 1),
        ('uint32', 0, (1 << 32) - 1),
        ('int32', -(1 << 31), (1 << 31) - 1),
    ):
        def in_range(value, low=minimum, high=maximum):
            return not isinstance(value, (int, float, Decimal)) or isinstance(value, bool) or low <= value <= high

        checker.checks(name)(in_range)

    @checker.checks('double')
    def finite_double(value):
        if not isinstance(value, (int, float, Decimal)) or isinstance(value, bool):
            return True
        try:
            return math.isfinite(float(value))
        except OverflowError:
            return False

    return checker


def validate_terminal_query(document, method, fixture):
    if fixture.keys() != TERMINAL_QUERY_CASES.keys():
        raise ValueError('unexpected terminal query fixture methods')
    cases = fixture[method]
    params, result = validators(document, method, format_checker=wire_formats())
    valid_params, valid_results = cases['validParams'], cases['validResults']
    expected_params, expected_results = TERMINAL_QUERY_CASES[method]
    if valid_params.keys() != expected_params or valid_results.keys() != expected_results:
        raise ValueError(f'{method}: missing or unexpected positive fixture cases')
    for value in valid_params.values():
        params.validate(value)
    for value in valid_results.values():
        result.validate(value)

    minimal = valid_results['minimal']
    missing = cases['missingResultFields']
    if sorted(missing) != sorted(minimal):
        raise ValueError(f'{method}: test omission of each field in the minimal result exactly once')
    invalid_fields = cases['invalidResultFields']
    if not invalid_fields or any(not isinstance(field, dict) or len(field) != 1 for field in invalid_fields):
        raise ValueError(f'{method}: expected single-field result overrides')
    invalid_results = cases['invalidResults']
    reject_all(params, cases['invalidParams'], 'invalidParams')
    reject_all(result, invalid_results, 'invalidResults')
    reject_all(result, [{k: v for k, v in minimal.items() if k != key} for key in missing], 'missingResultFields')
    reject_all(result, [minimal | field for field in invalid_fields], 'invalidResultFields')
    return (f'{method}: {len(valid_params)} valid params and {len(valid_results)} valid results accepted; '
            f'{len(cases["invalidParams"])} invalid params and '
            f'{len(invalid_results) + len(missing) + len(invalid_fields)} invalid results rejected')


STORAGE_METHODS = ('doc.get', 'doc.set', 'file.read', 'file.write', 'file.edit')


def invalid_object_payloads(baseline, overrides):
    if not isinstance(overrides, list) or not overrides:
        raise ValueError('expected a nonempty list of invalid cases')
    if any(isinstance(override, dict) and len(override) != 1 for override in overrides):
        raise ValueError('expected single-field overrides or non-object payloads')
    return ([{k: v for k, v in baseline.items() if k != field} for field in baseline]
            + [baseline | override if isinstance(override, dict) else override for override in overrides])


def validate_storage(document, method, fixture):
    if fixture.keys() != set(STORAGE_METHODS):
        raise ValueError('unexpected storage fixture methods')
    cases = fixture[method]
    if cases.keys() != {'valid', 'invalidParams', 'invalidResults'}:
        raise ValueError(f'{method}: unexpected fixture shape')
    params, result = validators(document, method, format_checker=wire_formats())
    valid = cases['valid']
    if not {'omitted', 'explicitNull', 'remote'} <= valid.keys():
        raise ValueError(f'{method}: missing omitted, explicitNull, or remote case')
    for case in valid.values():
        if case.keys() != {'params', 'result'}:
            raise ValueError(f'{method}: expected a params and result pair')
        params.validate(case['params'])
        result.validate(case['result'])

    baseline = valid['omitted']
    if baseline['params'].keys() != set(params.schema['required']):
        raise ValueError(f'{method}: omission baseline must use exactly the required params')
    invalid_params = invalid_object_payloads(baseline['params'], cases['invalidParams'])
    invalid_results = invalid_object_payloads(baseline['result'], cases['invalidResults'])
    reject_all(params, invalid_params, 'invalidParams')
    reject_all(result, invalid_results, 'invalidResults')
    return (f'{method}: {len(valid)} valid params and results accepted; '
            f'{len(invalid_params)} invalid params and {len(invalid_results)} invalid results rejected')


MACHINE_CASES = {
    'machine.add': {'omitted', 'nulls', 'target', 'via'},
    'machine.connect': {'omitted', 'nulls', 'unreachable', 'futureState'},
    'machine.exec': {'omitted', 'nulls', 'argv', 'line', 'zeroTimeout'},
    'machine.list': {'omitted', 'populated'},
    'machine.rename': {'omitted', 'nulls', 'via'},
    'machine.rm': {'omitted', 'extension'},
    'server.status': {'omitted', 'nulls', 'full'},
}


def invalid_results(fixture, method):
    row = fixture[method]
    overrides = row['invalidResults']
    if method in ('machine.connect', 'machine.rename'):
        overrides = overrides + fixture['machine.add']['invalidResults']
    results = invalid_object_payloads(row['valid']['omitted']['result'], overrides)
    if method == 'machine.list':
        results += [{'machines': [value]} for value in invalid_results(fixture, 'machine.connect')]
    return results


def validate_machine_contract(document, method, fixture):
    if fixture.keys() != MACHINE_CASES.keys():
        raise ValueError('unexpected machine/status fixture methods')
    row = fixture[method]
    if row.keys() != {'valid', 'invalidParams', 'invalidResults'}:
        raise ValueError(f'{method}: unexpected fixture keys')
    params, result = validators(document, method, format_checker=wire_formats())
    valid = row['valid']
    if valid.keys() != MACHINE_CASES[method]:
        raise ValueError(f'{method}: missing or unexpected positive cases')
    if valid['omitted']['params'].keys() != set(params.schema['required']):
        raise ValueError(f'{method}: omission baseline must use exactly the required params')
    for case in valid.values():
        if case.keys() != {'params', 'result'}:
            raise ValueError(f'{method}: expected a params and result pair')
        params.validate(case['params'])
        result.validate(case['result'])
    reject_all(params, row['invalidParams'], f'{method} invalidParams')
    malformed = invalid_results(fixture, method)
    reject_all(result, malformed, f'{method} invalidResults')
    return (f'{method}: {len(valid)} valid params and results accepted; '
            f'{len(row["invalidParams"])} invalid params and {len(malformed)} invalid results rejected')


TERMINAL_RPC_CASES = {
    'terminal.label': {'omitted', 'updated', 'cleared'},
    'terminal.kill': {'omitted', 'nulls', 'caller'},
    'terminal.rm': {'omitted', 'nulls', 'caller'},
    'terminal.interrupt': {'omitted', 'nulls', 'zero', 'fraction'},
    'terminal.keep': {'omitted', 'enabled', 'disabled'},
    'terminal.keys': {'omitted', 'nulls', 'caller'},
    'terminal.read': {'omitted', 'defaults', 'history', 'max'},
    'terminal.send': {'omitted', 'nulls', 'defaults', 'idle', 'working'},
    'terminal.wait': {'omitted', 'nulls', 'output', 'any', 'all'},
    'terminal.run': {'omitted', 'defaults', 'nulls', 'line', 'full'},
    'terminal.attach': {'omitted', 'defaults', 'observer'},
    'terminal.put': {'omitted', 'empty', 'remote'},
    'terminal.put_begin': {'omitted', 'zero', 'max'},
    'terminal.put_chunk': {'omitted', 'zero', 'max'},
    'terminal.put_abort': {'omitted', 'extension'},
    'terminal.put_finish': {'omitted', 'zero', 'max'},
}


def validate_terminal_rpc(document, method, fixture):
    if fixture.keys() != TERMINAL_RPC_CASES.keys():
        raise ValueError('unexpected terminal RPC fixture methods')
    row = fixture[method]
    if row.keys() != {'valid', 'invalidParams', 'invalidResults'}:
        raise ValueError(f'{method}: unexpected terminal RPC fixture keys')
    valid = row['valid']
    if valid.keys() != TERMINAL_RPC_CASES[method]:
        raise ValueError(f'{method}: missing or unexpected positive cases')
    params, result = validators(document, method, format_checker=wire_formats())
    for case in valid.values():
        if case.keys() != {'params', 'result'}:
            raise ValueError(f'{method}: expected a params and result pair')
        params.validate(case['params'])
        result.validate(case['result'])

    result_ref = result.schema['allOf'][0]['$ref']
    result_schema = document['components']['schemas'][result_ref.removeprefix('#/components/schemas/')]
    for field, schema in (('params', params.schema), ('result', result_schema)):
        baseline = valid['omitted'][field]
        if baseline.keys() != set(schema.get('required', [])):
            raise ValueError(f'{method}: {field} omission baseline must contain exactly the required fields')
        if set(schema.get('properties', {})) - {key for case in valid.values() for key in case[field]}:
            raise ValueError(f'{method}: positive cases do not cover all {field} properties')

    invalid_params = invalid_object_payloads(valid['omitted']['params'], row['invalidParams'])
    invalid_results = invalid_object_payloads(valid['omitted']['result'], row['invalidResults'])
    reject_all(params, invalid_params, f'{method} invalidParams')
    reject_all(result, invalid_results, f'{method} invalidResults')
    return (f'{method}: {len(valid)} valid params and results accepted; '
            f'{len(invalid_params)} invalid params and {len(invalid_results)} invalid results rejected')


SERVER_METHODS = ('hello', 'events.subscribe', 'server.restart', 'server.stop', 'rpc.discover')
OPENRPC_META_URI = 'https://meta.open-rpc.org/'
JSON_SCHEMA_TOOLS_URI = 'https://meta.json-schema.tools'
METASCHEMAS = {
    OPENRPC_META_URI: ('open-rpc-meta-schema.json', 'e5f534fb0dd9dd3598d26414e278a8c96e923ee7b54bef7009c499f4c71d0f82'),
    JSON_SCHEMA_TOOLS_URI: ('json-schema-tools.json', '88ca4358c24a2b03403e4558bd489bf0998cb62a2b6e30b6e593fb34c4a780c8'),
}
TERMINAL_REQUIRED = {'address', 'labels', 'argv', 'cwd', 'state', 'created_ms', 'screen', 'cols', 'rows'}


def discovery_registry(document):
    if next(m for m in document['methods'] if m['name'] == 'rpc.discover')['result']['schema'] != {'$ref': OPENRPC_META_URI}:
        raise ValueError('discovery no longer refers to the reviewed OpenRPC metaschema')
    registry = Registry()
    for uri, (filename, digest) in METASCHEMAS.items():
        raw = (ROOT / 'scripts/conformance/metaschemas' / filename).read_bytes()
        if hashlib.sha256(raw).hexdigest() != digest:
            raise ValueError(f'metaschema SHA-256 mismatch: {filename}')
        schema = json.loads(raw)
        Draft7Validator.check_schema(schema)
        registry = registry.with_resource(uri, Resource.from_contents(schema, default_specification=DRAFT7))
    return registry


def validate_server_contract(document, method, fixture):
    if fixture.keys() != set(SERVER_METHODS):
        raise ValueError('unexpected server RPC fixture methods')
    row = fixture[method]
    keys = {'validParams', 'invalidParams', 'validResults', 'invalidResults'}
    if method == 'events.subscribe':
        keys.add('invalidTerminalFields')
    if row.keys() != keys:
        raise ValueError(f'{method}: unexpected fixture keys')
    registry = discovery_registry(document) if method == 'rpc.discover' else Registry()
    params, result = validators(document, method, format_checker=wire_formats(), registry=registry)
    good_params, good_results = row['validParams'], row['validResults']
    if good_params['omitted'] != {}:
        raise ValueError(f'{method}: no parameters are required')
    for value in good_params.values():
        params.validate(value)
    for value in good_results.values():
        result.validate(value)
    bad_results = invalid_object_payloads(good_results['minimal'], row['invalidResults'])
    if method == 'events.subscribe':
        terminal = good_results['plain']['terminals'][0]
        baseline = {key: terminal[key] for key in TERMINAL_REQUIRED}
        bad_results += [{'seq': 1, 'terminals': [bad]} for bad in
                        invalid_object_payloads(baseline, row['invalidTerminalFields'])]
    if method == 'rpc.discover':
        result.validate(document)
    reject_all(params, row['invalidParams'], f'{method} invalidParams')
    reject_all(result, bad_results, f'{method} invalidResults')
    return (f'{method}: {len(good_params)} valid params and {len(good_results)} valid results accepted; '
            f'{len(row["invalidParams"])} invalid params and {len(bad_results)} invalid results rejected')


def main():
    if len(sys.argv) > 2:
        raise SystemExit('usage: validate_rpc_payload_contracts.py [fixture-directory]')
    directory = Path(sys.argv[1]) if len(sys.argv) == 2 else CONTRACTS
    document = json.loads(SCHEMA.read_text())
    groups = [
        ('templates-list', {'templates.list': validate_templates}),
        ('storage-rpc', dict.fromkeys(STORAGE_METHODS, validate_storage)),
        ('machine-rpc', dict.fromkeys(MACHINE_CASES, validate_machine_contract)),
        ('terminal-query', dict.fromkeys(TERMINAL_QUERY_CASES, validate_terminal_query)),
        ('terminal-rpc', dict.fromkeys(TERMINAL_RPC_CASES, validate_terminal_rpc)),
        ('server-rpc', dict.fromkeys(SERVER_METHODS, validate_server_contract)),
    ]
    names = [method['name'] for method in document['methods']]
    covered = [name for _, group in groups for name in group]
    if len(names) != len(set(names)) or len(covered) != len(set(covered)) or set(names) != set(covered):
        raise ValueError(f'method coverage mismatch: missing={sorted(set(names) - set(covered))}, '
                         f'extra={sorted(set(covered) - set(names))}')
    for filename, group in groups:
        fixture = json.loads((directory / f'{filename}.json').read_text(),
                             parse_float=Decimal, parse_constant=reject_constant)
        for method, validate in group.items():
            if method == 'templates.list':
                print(validate(document, fixture, require_empty=True))
            else:
                print(validate(document, method, fixture))


if __name__ == "__main__":
    main()
