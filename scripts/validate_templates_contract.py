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

from jsonschema import Draft7Validator

ROOT = Path(__file__).resolve().parents[1]
SCHEMA = ROOT / "schema/hc.openrpc.json"
CONTRACTS = ROOT / "src/jvmTest/resources/contracts"


def validators(document, name):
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
    return Draft7Validator(params_schema), Draft7Validator(result_schema)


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


if __name__ == "__main__":
    main()
