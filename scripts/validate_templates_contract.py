#!/usr/bin/env python3
"""Validate shared RPC fixtures with independent Draft 7 validation.

Run: nix develop --command python scripts/validate_templates_contract.py
Hosted alternative: python -m pip install 'jsonschema==4.26.0'
An optional fixture path validates templates.list only, for negative checks.
jsonschema is test-only and is not distributed in the SDK.
"""

import json
import sys
from pathlib import Path

from jsonschema import Draft7Validator, FormatChecker

ROOT = Path(__file__).resolve().parents[1]
SCHEMA = ROOT / "schema/hc.openrpc.json"
CONTRACTS = ROOT / "src/jvmTest/resources/contracts"


def validators(document, name, *, format_checker=None):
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
    return (Draft7Validator(params_schema, format_checker=format_checker),
            Draft7Validator(result_schema, format_checker=format_checker))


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
            return type(value) is not int or low <= value <= high

        checker.checks(name)(in_range)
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


def main():
    document = json.loads(SCHEMA.read_text())
    fixture = json.loads(Path(sys.argv[1] if len(sys.argv) > 1 else CONTRACTS / "templates-list.json").read_text())
    print(validate_templates(document, fixture))
    if len(sys.argv) > 1:
        return
    fixtures = json.loads((CONTRACTS / "rpc-payloads.json").read_text())
    expected = {
        "doc.get": {"omitted", "null", "value"},
        "doc.set": {"omitted", "null", "value"},
        "file.read": {"omitted", "null", "value"},
        "server.restart": {"omitted", "null", "value"},
        "machine.rm": {"machine"},
        "terminal.put_chunk": {"ordinary", "zero", "max"},
    }
    if set(fixtures) != set(expected):
        raise ValueError("unexpected RPC fixture methods")
    for name, ids in expected.items():
        cases = fixtures[name]
        valid = cases["valid"]
        if len(valid) != len(ids) or {case["id"] for case in valid} != ids:
            raise ValueError(f"unexpected valid cases for {name}")
        params, result = validators(document, name)
        for case in valid:
            params.validate(case["params"])
            result.validate(case["result"])
        if len(cases["invalidParams"]) != 3 or len(cases["invalidResults"]) != 3:
            raise ValueError(f"unexpected invalid case count for {name}")
        reject_all(params, cases["invalidParams"], f"{name} invalidParams")
        reject_all(result, cases["invalidResults"], f"{name} invalidResults")
        print(f"{name}: {len(valid)} valid pairs accepted; invalid params and results rejected")
    storage = json.loads((CONTRACTS / 'storage-rpc.json').read_text())
    for method in STORAGE_METHODS:
        print(validate_storage(document, method, storage))


if __name__ == "__main__":
    main()
