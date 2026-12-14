#!/usr/bin/env python3
"""Validate shared templates.list fixtures against the pinned OpenRPC schema.

Run: nix develop --command python scripts/validate_templates_contract.py
Hosted alternative: python -m pip install 'jsonschema==4.26.0'
then: python scripts/validate_templates_contract.py
jsonschema is MIT-licensed and is used only for tests, not distributed in the SDK.
An optional fixture path enables negative checks without editing the shared fixture.
"""

import json
import sys
from pathlib import Path

from jsonschema import Draft7Validator

ROOT = Path(__file__).resolve().parents[1]
SCHEMA = ROOT / "schema/hc.openrpc.json"
FIXTURE = ROOT / "src/jvmTest/resources/contracts/templates-list.json"


def main():
    document = json.loads(SCHEMA.read_text())
    fixture = json.loads(Path(sys.argv[1] if len(sys.argv) > 1 else FIXTURE).read_text())
    methods = [method for method in document["methods"] if method["name"] == "templates.list"]
    if len(methods) != 1:
        raise ValueError("expected exactly one templates.list method")
    method = methods[0]
    if method["paramStructure"] != "by-name" or not isinstance(method["params"], list):
        raise ValueError("expected by-name parameters")
    properties = {}
    required = []
    for param in method["params"]:
        name = param["name"]
        if not isinstance(name, str) or name in properties or not isinstance(param["schema"], dict):
            raise ValueError("invalid parameter definition")
        is_required = param.get("required", False)
        if not isinstance(is_required, bool):
            raise ValueError("invalid required flag")
        properties[name] = param["schema"]
        if is_required:
            required.append(name)
    params_schema = {
        "type": "object", "properties": properties, "required": required,
        "additionalProperties": False, "components": document["components"],
    }
    result_schema = {"allOf": [method["result"]["schema"]], "components": document["components"]}
    for schema in (params_schema, result_schema):
        Draft7Validator.check_schema(schema)
    Draft7Validator(params_schema).validate(fixture["params"])
    validator = Draft7Validator(result_schema)
    validator.validate(fixture["validResult"])
    invalid = fixture["invalidResults"]
    if not isinstance(invalid, list) or not invalid:
        raise ValueError("invalidResults must be a nonempty list")
    for index, result in enumerate(invalid):
        if validator.is_valid(result):
            raise ValueError(f"invalidResults[{index}] unexpectedly validates")
    print(f"templates.list: params and valid result accepted; {len(invalid)} invalid results rejected")


if __name__ == "__main__":
    main()
