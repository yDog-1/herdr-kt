#!/usr/bin/env python3
"""Build a deterministic, lossless RPC contract manifest from pinned OpenRPC."""

import argparse
import hashlib
import json
import math
import re
import sys
from dataclasses import dataclass
from decimal import Decimal, InvalidOperation
from pathlib import Path

import yaml


GENERATOR_VERSION = "0.4.0"
ROOT = Path(__file__).resolve().parents[1]
KOTLIN_OUTPUT = ROOT / "src/commonMain/kotlin/dev/herdr/sdk/rpc/generated/TemplatesRpc.kt"
BOUND_METHODS = (
    "templates.list",
    "server.status",
    "doc.get",
    "file.read",
    "file.write",
)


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


def json_values_equal(actual, expected):
    if type(actual) is not type(expected):
        return False
    if isinstance(expected, dict):
        return actual.keys() == expected.keys() and all(
            json_values_equal(actual[key], expected[key]) for key in expected
        )
    if isinstance(expected, list):
        return len(actual) == len(expected) and all(
            json_values_equal(actual_item, expected_item)
            for actual_item, expected_item in zip(actual, expected)
        )
    return actual == expected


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


@dataclass(frozen=True)
class Scalar:
    kotlin: str


@dataclass(frozen=True)
class ArrayOf:
    item: object


@dataclass(frozen=True)
class AnyJson:
    pass


@dataclass(frozen=True)
class Ref:
    model: str


@dataclass(frozen=True)
class Member:
    """One object property or one method parameter, derived from the schema."""

    json_name: str
    kotlin_name: str
    type: object
    required: bool
    nullable: bool


@dataclass(frozen=True)
class ModelDescriptor:
    kotlin_name: str
    fields: tuple


@dataclass(frozen=True)
class MethodDescriptor:
    json_name: str
    object_name: str
    function_name: str
    params: tuple
    result: str


INTEGER_FORMATS = {"uint": "ULong", "uint32": "UInt", "uint64": "ULong"}
INTEGER_MAXIMUMS = {"uint": 2**64 - 1, "uint32": 2**32 - 1, "uint64": 2**64 - 1}
SCALAR_DECODERS = {
    "String": "requiredString",
    "Boolean": "requiredBoolean",
    "UInt": "requiredUInt",
    "ULong": "requiredULong",
}
LEGACY_OPTIONAL_NULLABLE_STRINGS = {("TemplateInfo", "error")}
# Published object names that predate the derivation rule, kept schema-checked.
LEGACY_METHOD_NAMES = {"templates.list": ("TemplatesRpc", "list")}
# Renderers add this property to every model, so a schema property cannot use it.
RESERVED_MODEL_NAMES = frozenset({"additionalProperties"})
# Renderers add these parameters and locals to every method, so a schema param cannot use them.
RESERVED_METHOD_NAMES = frozenset({"session", "params"})
KOTLIN_KEYWORDS = frozenset(
    """
    as break class continue do else false for fun if in interface is null object package
    return super this throw true try typealias typeof val var when while
    """.split()
)


def quoted(text):
    return '"' + text.replace("\\", "\\\\").replace('"', '\\"') + '"'


def reject_keywords(location, schema, allowed):
    unexpected = set(schema) - allowed
    if unexpected:
        listed = ", ".join(repr(key) for key in sorted(unexpected))
        raise CodegenError(f"unsupported schema keyword {listed} at {location}")


def kotlin_identifier(location, json_name):
    if not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", json_name):
        raise CodegenError(f"unsupported schema name {json_name!r} at {location}")
    camel = json_name
    while True:
        head, separator, tail = camel.partition("_")
        if not separator:
            break
        if not tail or not head:
            raise CodegenError(f"unsupported schema name {json_name!r} at {location}")
        camel = head + tail[0].upper() + tail[1:]
    if camel in KOTLIN_KEYWORDS:
        raise CodegenError(
            f"schema name {json_name!r} maps to Kotlin keyword {camel!r} at {location}"
        )
    return camel


def parse_reference(location, reference):
    prefix = "#/components/schemas/"
    if not isinstance(reference, str) or not reference.startswith(prefix):
        raise CodegenError(f"unsupported schema reference {reference!r} at {location}")
    name = reference[len(prefix) :]
    if not re.fullmatch(r"[A-Za-z][A-Za-z0-9]*", name):
        raise CodegenError(f"unsupported schema reference {reference!r} at {location}")
    return name


def parse_type(location, schema):
    """Return (Kotlin type descriptor, nullable) for one supported JSON Schema."""
    if schema is True:
        return AnyJson(), False
    if not isinstance(schema, dict):
        raise CodegenError(f"unsupported schema at {location}: {schema!r}")
    reject_keywords(
        location,
        schema,
        {"type", "description", "format", "minimum", "maximum", "default", "items", "$ref", "anyOf"},
    )

    if "$ref" in schema:
        reject_keywords(location, schema, {"$ref", "description", "default"})
        return Ref(parse_reference(location, schema["$ref"])), False

    if "anyOf" in schema:
        reject_keywords(location, schema, {"anyOf", "description", "default"})
        alternatives = schema["anyOf"]
        if not isinstance(alternatives, list) or len(alternatives) != 2:
            raise CodegenError(
                f"unsupported anyOf at {location}: expected one nullable alternative"
            )
        nulls = [item for item in alternatives if item == {"type": "null"}]
        values = [item for item in alternatives if item != {"type": "null"}]
        if len(nulls) != 1 or len(values) != 1:
            raise CodegenError(
                f"unsupported anyOf at {location}: expected one nullable alternative"
            )
        parsed, nested_nullable = parse_type(location, values[0])
        if nested_nullable:
            raise CodegenError(f"unsupported nested nullability at {location}")
        return parsed, True

    declared = schema.get("type")
    if isinstance(declared, list):
        if len(declared) != 2 or declared.count("null") != 1:
            raise CodegenError(f"unsupported schema type union {declared!r} at {location}")
        narrowed = dict(schema)
        narrowed["type"] = [item for item in declared if item != "null"][0]
        parsed, nested_nullable = parse_type(location, narrowed)
        if nested_nullable:
            raise CodegenError(f"unsupported nested nullability at {location}")
        return parsed, True

    if declared == "string":
        reject_keywords(location, schema, {"type", "description", "default"})
        return Scalar("String"), False

    if declared == "boolean":
        reject_keywords(location, schema, {"type", "description", "default"})
        return Scalar("Boolean"), False

    if declared == "integer":
        reject_keywords(
            location,
            schema,
            {"type", "format", "minimum", "maximum", "description", "default"},
        )
        integer_format = schema.get("format")
        kotlin = INTEGER_FORMATS.get(integer_format)
        if kotlin is None:
            raise CodegenError(
                f"unsupported integer format {integer_format!r} at {location}"
            )
        minimum = schema.get("minimum")
        if minimum is not None and (type(minimum) is not int or minimum != 0):
            raise CodegenError(
                f"unsupported minimum {minimum!r} at {location}: unsigned integers start at 0"
            )
        maximum = schema.get("maximum")
        if maximum is not None and (
            type(maximum) is not int or maximum > INTEGER_MAXIMUMS[integer_format]
        ):
            raise CodegenError(f"unsupported maximum {maximum!r} at {location}")
        return Scalar(kotlin), False

    if declared == "array":
        reject_keywords(location, schema, {"type", "items", "description", "default"})
        items = schema.get("items")
        if items is None:
            raise CodegenError(f"missing array items at {location}")
        item, item_nullable = parse_type(f"{location}[]", items)
        if item_nullable:
            raise CodegenError(f"unsupported nullable array items at {location}")
        return ArrayOf(item), False

    if declared == "object":
        raise CodegenError(f"unsupported inline object schema at {location}")

    raise CodegenError(f"unsupported schema type {declared!r} at {location}")


def parse_member(location, json_name, schema, required):
    parsed, nullable = parse_type(location, schema)
    if not required and not nullable:
        raise CodegenError(f"unsupported optional non-nullable member at {location}")
    if not required and isinstance(schema, dict) and schema.get("default") is not None:
        raise CodegenError(
            f"unsupported non-null default on an optional nullable member at {location}"
        )
    return Member(
        json_name=json_name,
        kotlin_name=kotlin_identifier(location, json_name),
        type=parsed,
        required=required,
        nullable=nullable,
    )


def parse_model(components, name):
    location = f"components.schemas.{name}"
    schema = components.get(name)
    if not isinstance(schema, dict):
        raise CodegenError(f"missing component schema {name!r} at {location}")
    reject_keywords(location, schema, {"type", "properties", "required", "description"})
    if schema.get("type") != "object":
        raise CodegenError(f"unsupported component schema type at {location}")

    properties = schema.get("properties", {})
    required = schema.get("required", [])
    if not isinstance(properties, dict):
        raise CodegenError(f"component properties must be an object at {location}")
    if not isinstance(required, list) or any(not isinstance(item, str) for item in required):
        raise CodegenError(f"component required list is invalid at {location}")
    if len(set(required)) != len(required):
        raise CodegenError(f"duplicate required property at {location}")
    for json_name in required:
        if json_name not in properties:
            raise CodegenError(f"required property {json_name!r} is absent at {location}")

    order = [name for name in required] + sorted(set(properties) - set(required))
    fields = []
    kotlin_names = {}
    for json_name in order:
        member = parse_member(
            f"{location}.properties.{json_name}",
            json_name,
            properties[json_name],
            json_name in required,
        )
        if member.kotlin_name in kotlin_names:
            raise CodegenError(
                f"Kotlin property name {member.kotlin_name!r} collides at {location}"
            )
        if member.kotlin_name in RESERVED_MODEL_NAMES:
            raise CodegenError(
                f"schema property {member.kotlin_name!r} collides with generated"
                f" {member.kotlin_name} at {location}"
            )
        kotlin_names[member.kotlin_name] = json_name
        fields.append(member)

    for legacy_model, legacy_field in LEGACY_OPTIONAL_NULLABLE_STRINGS:
        if legacy_model != name:
            continue
        match = [field for field in fields if field.json_name == legacy_field]
        if (
            not match
            or match[0].required
            or not match[0].nullable
            or kotlin_type_text(match[0].type) != "String"
        ):
            raise CodegenError(
                f"legacy optional nullable string override no longer fits {location}.{legacy_field}"
            )
    return ModelDescriptor(kotlin_name=name, fields=tuple(fields))


def parse_method(methods, name):
    location = f"methods.{name}"
    method = methods.get(name)
    if method is None:
        raise CodegenError(f"bound RPC method {name!r} is not in the schema")
    reject_keywords(
        location,
        method,
        {"name", "params", "result", "paramStructure", "description", "errors"},
    )
    if method.get("paramStructure") != "by-name":
        raise CodegenError(f"unsupported {name} parameter structure")

    params = []
    kotlin_names = {}
    for index, param in enumerate(method["params"]):
        param_location = f"{location}.params[{index}]"
        if not isinstance(param, dict):
            raise CodegenError(f"parameter must be an object at {param_location}")
        reject_keywords(param_location, param, {"name", "required", "schema", "description"})
        param_name = param.get("name")
        if not isinstance(param_name, str) or not param_name:
            raise CodegenError(f"parameter name is invalid at {param_location}")
        if "schema" not in param:
            raise CodegenError(f"parameter schema is missing at {param_location}")
        required = param.get("required", False)
        if not isinstance(required, bool):
            raise CodegenError(f"parameter required flag must be boolean at {param_location}")
        member = parse_member(
            f"{location}.params.{param_name}",
            param_name,
            param["schema"],
            required,
        )
        if member.kotlin_name in kotlin_names:
            raise CodegenError(f"Kotlin parameter name collides at {location}")
        if member.kotlin_name in RESERVED_METHOD_NAMES:
            raise CodegenError(
                f"schema parameter {member.kotlin_name!r} collides with the generated"
                f" parameter or local {member.kotlin_name!r} at {param_location}"
            )
        if not isinstance(member.type, (Scalar, AnyJson)):
            raise CodegenError(
                f"unsupported parameter type {kotlin_type_text(member.type)} at {param_location}"
            )
        kotlin_names[member.kotlin_name] = param["name"]
        params.append(member)

    result_schema = method["result"]["schema"]
    result, nullable = parse_type(f"{location}.result", result_schema)
    if not isinstance(result, Ref) or nullable:
        raise CodegenError(f"unsupported {name} result: expected one component reference")

    parts = name.split(".")
    if any(not part for part in parts):
        raise CodegenError(f"unsupported RPC method name {name!r}")
    camel_parts = [kotlin_identifier(f"{location}.name", part) for part in parts]
    object_name = "".join(part[0].upper() + part[1:] for part in camel_parts) + "Rpc"
    function_name = camel_parts[-1]
    object_name, function_name = LEGACY_METHOD_NAMES.get(
        name, (object_name, function_name)
    )
    return MethodDescriptor(
        json_name=name,
        object_name=object_name,
        function_name=function_name,
        params=tuple(params),
        result=result.model,
    )


def referenced_models(type_, found):
    if isinstance(type_, Ref):
        found.append(type_.model)
    elif isinstance(type_, ArrayOf):
        referenced_models(type_.item, found)


def collect_descriptors(document, bound_methods):
    methods = {method["name"]: method for method in document.get("methods", [])}
    components = document.get("components", {}).get("schemas", {})
    descriptors = [parse_method(methods, name) for name in bound_methods]

    pending = []
    for descriptor in descriptors:
        for param in descriptor.params:
            referenced_models(param.type, pending)
        pending.append(descriptor.result)

    models = {}
    while pending:
        name = pending.pop(0)
        if name in models:
            continue
        model = parse_model(components, name)
        models[name] = model
        for field in model.fields:
            referenced_models(field.type, pending)
    decoders = {}
    for name in models:
        decoder = decoder_name(name)
        if decoder in decoders:
            raise CodegenError(
                f"decode function name {decoder!r} collides between {decoders[decoder]!r} and {name!r}"
            )
        decoders[decoder] = name
    return tuple(sorted(descriptors, key=lambda item: item.json_name)), tuple(
        models[name] for name in sorted(models)
    )


def kotlin_type_text(type_):
    if isinstance(type_, Scalar):
        return type_.kotlin
    if isinstance(type_, ArrayOf):
        return f"List<{kotlin_type_text(type_.item)}>"
    if isinstance(type_, AnyJson):
        return "JsonElement"
    if isinstance(type_, Ref):
        return type_.model
    raise CodegenError(f"unsupported Kotlin type {type_!r}")


def member_type_text(model_name, member):
    inner = kotlin_type_text(member.type)
    if (model_name, member.json_name) in LEGACY_OPTIONAL_NULLABLE_STRINGS:
        return "OptionalNullableString"
    if member.required:
        return f"{inner}?" if member.nullable else inner
    return f"OptionalNullable<{inner}>"


def decode_expression(type_, accessor, json_name):
    if isinstance(type_, Ref):
        return f"{decoder_name(type_.model)}({accessor})"
    if isinstance(type_, AnyJson):
        return accessor
    if isinstance(type_, ArrayOf):
        item = decode_expression(type_.item, "it", json_name)
        return f"{accessor}.requiredArray({quoted(json_name)}).map {{ {item} }}"
    if isinstance(type_, Scalar):
        decoder = SCALAR_DECODERS.get(type_.kotlin)
        if decoder is None:
            raise CodegenError(f"unsupported scalar {type_.kotlin!r}")
        return f"{accessor}.{decoder}({quoted(json_name)})"
    raise CodegenError(f"unsupported Kotlin type {type_!r}")


def member_decode_expression(model_name, member):
    json_name = quoted(member.json_name)
    if (model_name, member.json_name) in LEGACY_OPTIONAL_NULLABLE_STRINGS:
        return f"value.optionalNullableString({json_name})"
    if member.required and not member.nullable:
        return decode_expression(
            member.type, f"value.requiredValue({json_name})", member.json_name
        )
    if member.required and member.nullable:
        inner = decode_expression(member.type, "it", member.json_name)
        return f"value.requiredValue({json_name}).let {{ if (it is JsonNull) null else {inner} }}"
    inner = decode_expression(member.type, "it", member.json_name)
    return f"value.optionalNullable({json_name}) {{ {inner} }}"


def member_default(model_name, field):
    if field.required:
        return ""
    if (model_name, field.json_name) in LEGACY_OPTIONAL_NULLABLE_STRINGS:
        return " = OptionalNullableString.Omitted"
    return " = OptionalNullable.Omitted"


def render_model(model_name, model):
    lines = [f"public data class {model.kotlin_name}("]
    for field in model.fields:
        lines.append(
            f"    public val {field.kotlin_name}: {member_type_text(model_name, field)}"
            f"{member_default(model_name, field)},"
        )
    lines.append("    public val additionalProperties: Map<String, JsonElement> = emptyMap(),")
    lines.append(")")
    return "\n".join(lines)


MAX_LINE_LENGTH = 120


def decoder_name(model_name):
    """Decode function for one model: the model name without a trailing Result."""
    stripped = model_name[: -len("Result")] if model_name.endswith("Result") else model_name
    return f"decode{stripped or model_name}"


def member_assignment(model_name, field):
    expression = member_decode_expression(model_name, field)
    line = f"        {field.kotlin_name} = {expression},"
    if len(line) <= MAX_LINE_LENGTH:
        return line
    if not field.required and (model_name, field.json_name) not in LEGACY_OPTIONAL_NULLABLE_STRINGS:
        inner = decode_expression(field.type, "it", field.json_name)
        return (
            f"        {field.kotlin_name} =\n"
            f"            value.optionalNullable({quoted(field.json_name)}) {{\n"
            f"                {inner}\n"
            f"            }},"
        )
    return f"        {field.kotlin_name} =\n            {expression},"


def render_decoder(model_name, model):
    fields = [member_assignment(model_name, field) for field in model.fields]
    names = ", ".join(quoted(field.json_name) for field in model.fields)
    additional = f"        additionalProperties = value - setOf({names}),"
    if len(additional) > 100:
        entries = "".join(
            f"\n                    {quoted(field.json_name)}," for field in model.fields
        )
        additional = (
            "        additionalProperties ="
            "\n            value -"
            "\n                setOf("
            + entries
            + "\n                ),"
        )
    return (
        f"private fun {decoder_name(model.kotlin_name)}(element: JsonElement): {model.kotlin_name} {{\n"
        f"    val value = element.requiredObject({quoted(model.kotlin_name)})\n"
        f"    return {model.kotlin_name}(\n"
        + "\n".join(fields)
        + "\n"
        + additional
        + "\n    )\n"
        "}"
    )


def param_type_text(param):
    inner = kotlin_type_text(param.type)
    if param.required:
        return f"{inner}?" if param.nullable else inner
    return f"OptionalNullable<{inner}>"


def render_param_encoding(param):
    json_name = quoted(param.json_name)
    kotlin_name = param.kotlin_name
    encoded = "it" if isinstance(param.type, AnyJson) else f"JsonPrimitive(it)"
    if param.required and not param.nullable:
        value = kotlin_name if isinstance(param.type, AnyJson) else f"JsonPrimitive({kotlin_name})"
        return f"put({json_name}, {value})"
    if param.required and param.nullable:
        if isinstance(param.type, AnyJson):
            return f"put({json_name}, {kotlin_name} ?: JsonNull)"
        return f"put({json_name}, {kotlin_name}?.let {{ JsonPrimitive(it) }} ?: JsonNull)"
    return f"{kotlin_name}.writeTo({json_name}, this) {{ {encoded} }}"


def render_method(method):
    ordered = [param for param in method.params if param.required] + [
        param for param in method.params if not param.required
    ]
    declaration = ["        session: HerdrSession,"]
    for param in ordered:
        default = (
            ""
            if param.required
            else " = OptionalNullable.Omitted"
        )
        declaration.append(
            f"        {param.kotlin_name}: {param_type_text(param)}{default},"
        )
    if not ordered:
        body = f"{decoder_name(method.result)}(session.call({quoted(method.json_name)}))"
        signature = f"    public suspend fun {method.function_name}(session: HerdrSession): {method.result}"
        single = f"{signature} = {body}"
        method_body = (
            single
            if len(single) <= MAX_LINE_LENGTH
            else f"{signature} =\n        {body}"
        )
        return f"public object {method.object_name} {{\n{method_body}\n}}"
    lines = [f"public object {method.object_name} {{"]
    lines.append(f"    public suspend fun {method.function_name}(")
    lines.extend(declaration)
    lines.append(f"    ): {method.result} {{")
    lines.append("        val params =")
    lines.append("            buildJsonObject {")
    for param in ordered:
        lines.append(f"                {render_param_encoding(param)}")
    lines.append("            }")
    lines.append(
        f"        return {decoder_name(method.result)}(session.call({quoted(method.json_name)}, params))"
    )
    lines.append("    }")
    lines.append("}")
    return "\n".join(lines)


RUNTIME_HELPERS = '''
/** Distinguishes an omitted optional nullable string from explicit null and a value. */
public sealed interface OptionalNullableString {
    public data object Omitted : OptionalNullableString

    public data object Null : OptionalNullableString

    public data class Value(
        public val value: String,
    ) : OptionalNullableString
}

/** Distinguishes omission, explicit null, and a supplied value for optional nullable fields. */
public sealed interface OptionalNullable<out T> {
    public data object Omitted : OptionalNullable<Nothing>

    public data object Null : OptionalNullable<Nothing>

    public data class Value<T>(
        public val value: T,
    ) : OptionalNullable<T>
}

private inline fun <T> OptionalNullable<T>.writeTo(
    name: String,
    builder: JsonObjectBuilder,
    encode: (T) -> JsonElement,
) {
    when (this) {
        is OptionalNullable.Omitted -> Unit
        is OptionalNullable.Null -> builder.put(name, JsonNull)
        is OptionalNullable.Value -> builder.put(name, encode(value))
    }
}

private fun JsonObject.requiredValue(name: String): JsonElement =
    get(name) ?: throw IllegalArgumentException("Missing required field '$name'")

private fun JsonElement.requiredObject(name: String): JsonObject =
    this as? JsonObject ?: throw IllegalArgumentException("Expected object for '$name'")

private fun JsonElement.requiredArray(name: String): JsonArray =
    this as? JsonArray ?: throw IllegalArgumentException("Expected array for '$name'")

private fun <T> JsonObject.optionalNullable(
    name: String,
    decode: (JsonElement) -> T,
): OptionalNullable<T> =
    when (val element = this[name]) {
        null -> OptionalNullable.Omitted
        JsonNull -> OptionalNullable.Null
        else -> OptionalNullable.Value(decode(element))
    }

private fun JsonObject.optionalNullableString(name: String): OptionalNullableString =
    when (val element = this[name]) {
        null -> OptionalNullableString.Omitted
        JsonNull -> OptionalNullableString.Null
        else -> OptionalNullableString.Value(element.requiredString(name))
    }

private fun JsonElement.requiredString(name: String): String {
    val value = jsonPrimitive
    require(value.isString) { "Expected string for '$name'" }
    return value.content
}

private fun JsonElement.requiredUInt(name: String): UInt {
    val value = requiredULong(name)
    require(value <= UInt.MAX_VALUE.toULong()) { "Unsigned integer is out of range for '$name'" }
    return value.toUInt()
}

private fun JsonElement.requiredULong(name: String): ULong {
    val value = jsonPrimitive
    require(!value.isString) { "Expected unsigned integer for '$name'" }
    return value.content.toUnsignedIntegerOrNull()
        ?: throw IllegalArgumentException("Invalid unsigned integer for '$name'")
}

private fun JsonElement.requiredBoolean(name: String): Boolean {
    val value = jsonPrimitive
    require(!value.isString) { "Expected boolean for '$name'" }
    return when (value.content) {
        "true" -> true
        "false" -> false
        else -> throw IllegalArgumentException("Expected boolean for '$name'")
    }
}

private const val NO_DECIMAL_SHIFT = 0
private const val MAX_UNSIGNED_DECIMAL_DIGITS = 20
private val JSON_NUMBER = Regex("""-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?""")

private fun String.toUnsignedIntegerOrNull(): ULong? =
    if (!JSON_NUMBER.matches(this)) {
        null
    } else {
        val exponentMarker = indexOfAny(charArrayOf('e', 'E'))
        val mantissa = if (exponentMarker < 0) this else substring(0, exponentMarker)
        val decimalPoint = mantissa.indexOf('.')
        val fractionDigits = if (decimalPoint < 0) NO_DECIMAL_SHIFT else mantissa.length - decimalPoint - 1
        val digits = mantissa.removePrefix("-").replace(".", "")
        val exponent =
            if (exponentMarker < 0) {
                NO_DECIMAL_SHIFT
            } else {
                substring(exponentMarker + 1).toIntOrNull()
            }
        when {
            digits.all { it == '0' } -> {
                0uL
            }

            startsWith('-') || exponent == null -> {
                null
            }

            else -> {
                digits
                    .dropWhile { it == '0' }
                    .withDecimalScale(exponent.toLong() - fractionDigits)
                    ?.toULongOrNull()
            }
        }
    }

private fun String.withDecimalScale(scale: Long): String? =
    when {
        scale == NO_DECIMAL_SHIFT.toLong() -> {
            this
        }

        scale < NO_DECIMAL_SHIFT -> {
            val trailingZeroCount = -scale
            if (trailingZeroCount > length) {
                null
            } else {
                val digitsToDrop = trailingZeroCount.toInt()
                if (takeLast(digitsToDrop).all { it == '0' }) dropLast(digitsToDrop) else null
            }
        }

        scale > MAX_UNSIGNED_DECIMAL_DIGITS -> {
            null
        }

        else -> {
            this + "0".repeat(scale.toInt())
        }
    }.takeIf {
        it != null && it.length <= MAX_UNSIGNED_DECIMAL_DIGITS
    }
'''


HEADER = """// Generated by scripts/rpc_codegen.py __VERSION__.
// Schema SHA-256: __SHA256__.
// Bound methods: __BOUND__.
@file:Suppress("TooManyFunctions")
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package dev.herdr.sdk.rpc.generated

import dev.herdr.sdk.session.HerdrSession
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put"""


def generate_kotlin_bindings(document, bound_methods=BOUND_METHODS):
    methods, models = collect_descriptors(document, bound_methods)
    header = (
        HEADER.replace("__VERSION__", GENERATOR_VERSION)
        .replace("__SHA256__", document["schema_sha256"])
        .replace("__BOUND__", ", ".join(method.json_name for method in methods))
    )
    parts = [
        header,
        RUNTIME_HELPERS.strip("\n"),
        *(render_model(model.kotlin_name, model) for model in models),
        *(render_method(method) for method in methods),
        *(render_decoder(model.kotlin_name, model) for model in models),
    ]
    source = "\n\n".join(part.strip("\n") for part in parts) + "\n"
    for number, line in enumerate(source.splitlines(), start=1):
        if len(line) > MAX_LINE_LENGTH:
            raise CodegenError(
                f"generated Kotlin line {number} exceeds {MAX_LINE_LENGTH} columns: {line.strip()!r}"
            )
    return source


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
    parser.add_argument("--kotlin-output", type=Path)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args(argv)

    try:
        manifest = generate_manifest(args.schema, args.lock)
        expected = render_manifest(manifest)
        expected_kotlin = generate_kotlin_bindings(manifest) if args.kotlin_output else None
        if args.check:
            try:
                actual = args.output.read_bytes()
            except FileNotFoundError as error:
                raise CodegenError(f"generated contract manifest is missing: {args.output}") from error
            if actual != expected:
                raise CodegenError(f"generated contract manifest is stale: {args.output}")
            if args.kotlin_output:
                try:
                    actual_kotlin = args.kotlin_output.read_text(encoding="utf-8")
                except FileNotFoundError as error:
                    raise CodegenError(f"generated Kotlin bindings are missing: {args.kotlin_output}") from error
                if actual_kotlin != expected_kotlin:
                    raise CodegenError(f"generated Kotlin bindings are stale: {args.kotlin_output}")
        else:
            args.output.parent.mkdir(parents=True, exist_ok=True)
            args.output.write_bytes(expected)
            if args.kotlin_output:
                args.kotlin_output.parent.mkdir(parents=True, exist_ok=True)
                args.kotlin_output.write_text(expected_kotlin, encoding="utf-8", newline="\n")
    except (CodegenError, OSError) as error:
        print(error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
