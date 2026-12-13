#!/usr/bin/env python3
"""Build a deterministic, lossless RPC contract manifest from pinned OpenRPC."""

import argparse
import hashlib
import json
import math
import re
import sys
from decimal import Decimal, InvalidOperation
from pathlib import Path

import yaml


GENERATOR_VERSION = "0.1.0"
ROOT = Path(__file__).resolve().parents[1]


class CodegenError(Exception):
    pass


class UniqueKeyLoader(yaml.BaseLoader):
    def construct_object(self, node, deep=False):
        if isinstance(node, yaml.nodes.MappingNode):
            expected_tag = yaml.resolver.BaseResolver.DEFAULT_MAPPING_TAG
        elif isinstance(node, yaml.nodes.SequenceNode):
            expected_tag = yaml.resolver.BaseResolver.DEFAULT_SEQUENCE_TAG
        else:
            expected_tag = yaml.resolver.BaseResolver.DEFAULT_SCALAR_TAG

        if node.tag != expected_tag:
            raise yaml.constructor.ConstructorError(
                "while constructing a lock document",
                node.start_mark,
                f"unsupported YAML collection tag {node.tag!r}",
                node.start_mark,
            )
        return super().construct_object(node, deep=deep)


def construct_unique_mapping(loader, node, deep=False):
    mapping = {}
    for key_node, value_node in node.value:
        key = loader.construct_object(key_node, deep=deep)
        if not isinstance(key, str):
            raise yaml.constructor.ConstructorError(
                "while constructing a mapping",
                node.start_mark,
                "mapping keys must be strings",
                key_node.start_mark,
            )
        if key in mapping:
            raise yaml.constructor.ConstructorError(
                "while constructing a mapping",
                node.start_mark,
                f"duplicate key {key!r}",
                key_node.start_mark,
            )
        mapping[key] = loader.construct_object(value_node, deep=deep)
    return mapping


UniqueKeyLoader.add_constructor(
    yaml.resolver.BaseResolver.DEFAULT_MAPPING_TAG,
    construct_unique_mapping,
)


def pinned_schema_sha256(lock_path):
    try:
        lock = yaml.load(lock_path.read_text(encoding="utf-8"), Loader=UniqueKeyLoader)
    except RecursionError as error:
        raise CodegenError(
            f"upstream lock nesting exceeds parser limit: {lock_path}"
        ) from error
    except (yaml.YAMLError, ValueError) as error:
        raise CodegenError(f"invalid upstream lock {lock_path}: {error}") from error

    if not isinstance(lock, dict):
        raise CodegenError(f"upstream lock must be a YAML mapping: {lock_path}")
    core = lock.get("core")
    schema = core.get("schema") if isinstance(core, dict) else None
    digest = schema.get("sha256") if isinstance(schema, dict) else None
    if not isinstance(digest, str) or not re.fullmatch(r"[0-9a-f]{64}", digest):
        raise CodegenError(f"Core schema SHA-256 is missing from {lock_path}")
    return digest


def validate_methods(document):
    if not isinstance(document, dict):
        raise CodegenError("OpenRPC document must be a JSON object")
    unknown_fields = document.keys() - {"openrpc", "info", "components", "methods"}
    if unknown_fields:
        fields = ", ".join(sorted(unknown_fields))
        raise CodegenError(f"unrecognized OpenRPC document fields: {fields}")
    methods = document.get("methods")
    if not isinstance(methods, list) or not methods:
        raise CodegenError("OpenRPC document must contain a non-empty methods array")

    names = set()
    for index, method in enumerate(methods):
        if not isinstance(method, dict):
            raise CodegenError(f"methods[{index}] must be an object")
        name = method.get("name")
        if not isinstance(name, str) or not name:
            raise CodegenError(f"methods[{index}].name must be a non-empty string")
        if name in names:
            raise CodegenError(f"duplicate RPC method name: {name}")
        names.add(name)

        params = method.get("params")
        if not isinstance(params, list):
            raise CodegenError(f"{name}.params must be an array")
        param_names = set()
        for param_index, param in enumerate(params):
            if not isinstance(param, dict):
                raise CodegenError(f"{name}.params[{param_index}] must be an object")
            param_name = param.get("name")
            if not isinstance(param_name, str) or not param_name:
                raise CodegenError(
                    f"{name}.params[{param_index}].name must be a non-empty string"
                )
            if param_name in param_names:
                raise CodegenError(
                    f"duplicate parameter name in {name}: {param_name}"
                )
            param_names.add(param_name)
            if "schema" not in param:
                raise CodegenError(f"{name}.{param_name} is missing its schema")
            if "required" in param and not isinstance(param["required"], bool):
                raise CodegenError(f"{name}.{param_name}.required must be a boolean")

        result = method.get("result")
        if not isinstance(result, dict) or "schema" not in result:
            raise CodegenError(f"{name}.result must contain a schema")
    return methods


def parse_schema_float(token):
    try:
        exact = Decimal(token)
        value = float(token)
    except (InvalidOperation, OverflowError, ValueError) as error:
        raise CodegenError(f"invalid JSON number: {token}") from error
    if not math.isfinite(value) or Decimal(str(value)) != exact:
        raise CodegenError(f"JSON number cannot be represented without precision loss: {token}")
    return value


def reject_nonstandard_json_constant(token):
    raise CodegenError(f"non-standard JSON constant: {token}")


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise CodegenError(f"duplicate JSON object key: {key}")
        result[key] = value
    return result


def generate_manifest(schema_path, lock_path):
    try:
        source_bytes = schema_path.read_bytes()
        document = json.loads(
            source_bytes,
            parse_float=parse_schema_float,
            parse_constant=reject_nonstandard_json_constant,
            object_pairs_hook=unique_object,
        )
    except OSError as error:
        raise CodegenError(f"cannot read schema {schema_path}: {error}") from error
    except json.JSONDecodeError as error:
        raise CodegenError(f"invalid JSON in {schema_path}: {error}") from error

    actual_sha256 = hashlib.sha256(source_bytes).hexdigest()
    try:
        expected_sha256 = pinned_schema_sha256(lock_path)
    except OSError as error:
        raise CodegenError(f"cannot read upstream pin {lock_path}: {error}") from error
    if actual_sha256 != expected_sha256:
        raise CodegenError(
            f"schema SHA-256 {actual_sha256} does not match upstream.lock "
            f"({expected_sha256})"
        )

    methods = validate_methods(document)
    components = document.get("components", {})
    if not isinstance(components, dict):
        raise CodegenError("OpenRPC components must be an object")
    schemas = components.get("schemas", {})
    if not isinstance(schemas, dict):
        raise CodegenError("OpenRPC components.schemas must be an object")
    return {
        "generator_version": GENERATOR_VERSION,
        "schema_sha256": actual_sha256,
        "openrpc": document.get("openrpc"),
        "info": document.get("info"),
        "components": components,
        "methods": methods,
    }


def render_manifest(manifest):
    text = json.dumps(
        manifest, ensure_ascii=False, indent=2, sort_keys=True, allow_nan=False
    ) + "\n"
    return text.encode("utf-8")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--schema", type=Path, default=ROOT / "schema/hc.openrpc.json")
    parser.add_argument("--lock", type=Path, default=ROOT / "upstream.lock")
    parser.add_argument("--output", type=Path, default=ROOT / "codegen/rpc-contracts.json")
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args(argv)

    try:
        expected = render_manifest(generate_manifest(args.schema, args.lock))
        if args.check:
            try:
                actual = args.output.read_bytes()
            except FileNotFoundError as error:
                raise CodegenError(f"generated contract manifest is missing: {args.output}") from error
            if actual != expected:
                raise CodegenError(f"generated contract manifest is stale: {args.output}")
        else:
            args.output.parent.mkdir(parents=True, exist_ok=True)
            args.output.write_bytes(expected)
    except (CodegenError, OSError) as error:
        print(error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
