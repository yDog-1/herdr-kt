#!/usr/bin/env python3
"""Build a deterministic, lossless RPC contract manifest from pinned OpenRPC."""

import argparse
import hashlib
import json
import math
import re
import sys
from dataclasses import dataclass, replace
from decimal import Decimal, InvalidOperation
from pathlib import Path

import yaml


GENERATOR_VERSION = "0.7.0"
ROOT = Path(__file__).resolve().parents[1]
KOTLIN_OUTPUT = ROOT / "src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/generated/TemplatesRpc.kt"
PINNED_SCHEMA = ROOT / "schema/hc.openrpc.json"
BOUND_METHODS = (
    "templates.list",
    "server.status",
    "doc.get",
    "doc.set",
    "file.read",
    "file.write",
    "file.edit",
    "machine.list",
    "machine.exec",
    "terminal.list",
    "terminal.get",
    "terminal.read",
    "terminal.label",
    "terminal.keys",
    "terminal.keep",
    "terminal.kill",
    "terminal.rm",
    "terminal.run",
    "terminal.send",
    "terminal.wait",
    "terminal.interrupt",
    "terminal.put",
    "rpc.discover",
    "hello",
    "server.stop",
    "server.restart",
    "terminal.put_begin",
    "terminal.put_chunk",
    "terminal.put_finish",
    "terminal.put_abort",
    "terminal.attach",
    "machine.add",
    "machine.connect",
    "machine.rename",
    "machine.rm",
    "events.subscribe",
)
PREVIEW_METHODS = (
    "machine.access", "machine.block", "network.invite.cancel", "network.invite.create",
    "network.invite.list", "network.leave", "network.login.cancel", "network.login.start",
    "network.login.wait", "network.relays", "network.status",
)
UNBOUND_METHODS = {}
REFUSED_RAW_CALLS = {
    "hello": (
        "connect negotiates hello; read HelloRpc.result(session) instead"
    ),
}
# Decoders the public event layer reuses, so an event's record shape comes from
# the same generated code as the RPC result rather than a second copy.
INTERNAL_DECODERS = frozenset({"Terminal", "Foreground", "Status"})
# hello opens a session instead of calling on an active session.
SESSION_RESULT_METHODS = frozenset({"hello"})
PARAM_KOTLIN_NAMES = {("machine.add", "session"): "sessionName"}
CANDIDATE_PARAM_KOTLIN_NAMES = {("stream.open", "session"): "checkedSession"}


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
            f"schema SHA-256 {actual_sha256} does not match {lock_path.name} "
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
    minimum_size: object = None
    maximum_size: object = None


@dataclass(frozen=True)
class MapOf:
    value: object


@dataclass(frozen=True)
class AnyJson:
    pass


@dataclass(frozen=True)
class Ref:
    name: str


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
class EnumDescriptor:
    """A closed set of wire words; unknown words stay representable."""

    kotlin_name: str
    values: tuple


@dataclass(frozen=True)
class MethodDescriptor:
    json_name: str
    object_name: str
    function_name: str
    params: tuple
    result_type: object
    description: str


INTEGER_FORMATS = {
    "uint": "ULong",
    "uint32": "UInt",
    "uint64": "ULong",
    "uint16": "UShort",
    "uint8": "UByte",
    "int32": "Int",
}
INTEGER_RANGES = {
    "uint": (0, 2**64 - 1),
    "uint32": (0, 2**32 - 1),
    "uint64": (0, 2**64 - 1),
    "uint16": (0, 2**16 - 1),
    "uint8": (0, 2**8 - 1),
    "int32": (-(2**31), 2**31 - 1),
}
NUMBER_FORMATS = {"double": "Double"}
SCALAR_DECODERS = {
    "String": "requiredString",
    "Boolean": "requiredBoolean",
    "Int": "requiredInt",
    "UInt": "requiredUInt",
    "ULong": "requiredULong",
    "UShort": "requiredUShort",
    "UByte": "requiredUByte",
    "Double": "requiredDouble",
}
LEGACY_OPTIONAL_NULLABLE_STRINGS = {("TemplateInfo", "error")}
# Published object names that predate the derivation rule, kept schema-checked.
LEGACY_METHOD_NAMES = {"templates.list": ("TemplatesRpc", "list")}
# The OpenRPC meta-schema result of rpc.discover has no local component; the pinned
# schema references https://meta.open-rpc.org/. The SDK returns the whole document
# as JsonElement instead of inventing a partial model. See docs/spec/rpc-codegen.md.
AUXILIARY_RESULT_REFS = frozenset({"https://meta.open-rpc.org/"})
# Renderers add this property to every model, so a schema property cannot use it.
RESERVED_MODEL_NAMES = frozenset({"additionalProperties"})
# Renderers add these parameters and locals to every method, so a schema param cannot use them.
RESERVED_METHOD_NAMES = frozenset({"session", "params"})
# The generated enum interface adds this case for wire words the schema does not list.
RESERVED_ENUM_NAMES = frozenset({"Unknown"})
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


def camel_name(location, json_name):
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
    return camel


def kotlin_identifier(location, json_name):
    camel = camel_name(location, json_name)
    return f"`{camel}`" if camel in KOTLIN_KEYWORDS else camel


def title_case(name):
    return name[0].upper() + name[1:]


def parse_reference(location, reference):
    prefix = "#/components/schemas/"
    if not isinstance(reference, str) or not reference.startswith(prefix):
        raise CodegenError(f"unsupported schema reference {reference!r} at {location}")
    name = reference[len(prefix) :]
    if not re.fullmatch(r"[A-Za-z][A-Za-z0-9]*", name):
        raise CodegenError(f"unsupported schema reference {reference!r} at {location}")
    return name


def enum_entry_name(location, value):
    if not isinstance(value, str) or not value:
        raise CodegenError(f"enum value must be a non-empty string at {location}")
    entry = title_case(camel_name(location, value))
    if entry in RESERVED_ENUM_NAMES:
        raise CodegenError(f"enum value {value!r} collides with {entry!r} at {location}")
    return entry


def parse_enum_values(location, schema):
    reject_keywords(location, schema, {"type", "enum", "description", "default"})
    if schema.get("type") != "string":
        raise CodegenError(f"unsupported enum type at {location}")
    raw = schema.get("enum")
    if not isinstance(raw, list) or not raw:
        raise CodegenError(f"enum values must be a non-empty array at {location}")
    values = []
    entries = set()
    for value in raw:
        entry = enum_entry_name(location, value)
        if entry in entries:
            raise CodegenError(f"enum values collide on {entry!r} at {location}")
        entries.add(entry)
        values.append((value, entry))
    return tuple(values)


class Resolver:
    """Collects the declarations that referenced types need, by derived name."""

    def __init__(self, components):
        self.components = components
        self.models = {}
        self.enums = {}
        self.claimed = set(components)
        self.registrations = {}

    def claim_inline(self, location, name):
        if name in self.claimed:
            raise CodegenError(f"inline schema name {name!r} collides at {location}")
        self.claimed.add(name)
        return name

    def register_object(self, location, name, schema):
        self.registrations[name] = ("object", schema, location)
        return Ref(name)

    def register_enum(self, location, name, values):
        self.registrations[name] = ("enum", values, location)
        return Ref(name)

    def declare(self, name):
        if name in self.models or name in self.enums:
            return
        location = f"components.schemas.{name}"
        if name in self.registrations:
            kind, payload, declared_location = self.registrations[name]
            if kind == "object":
                self.models[name] = parse_model(self, declared_location, name, payload)
            else:
                self.enums[name] = EnumDescriptor(name, payload)
            return
        schema = self.components.get(name)
        if not isinstance(schema, dict):
            raise CodegenError(f"missing component schema {name!r} at {location}")
        if "enum" in schema:
            self.enums[name] = EnumDescriptor(name, parse_enum_values(location, schema))
            return
        self.models[name] = parse_model(self, location, name, schema)

    def references(self, type_, found):
        if isinstance(type_, Ref):
            found.append(type_.name)
        elif isinstance(type_, ArrayOf):
            self.references(type_.item, found)
        elif isinstance(type_, MapOf):
            self.references(type_.value, found)


def parse_type(resolver, location, schema, hint):
    """Return (Kotlin type descriptor, nullable) for one JSON Schema."""
    if schema is True:
        return AnyJson(), False
    if not isinstance(schema, dict):
        raise CodegenError(f"unsupported schema at {location}: {schema!r}")
    reject_keywords(
        location,
        schema,
        {
            "type",
            "description",
            "format",
            "minimum",
            "maximum",
            "default",
            "items",
            "minItems",
            "maxItems",
            "properties",
            "required",
            "additionalProperties",
            "enum",
            "$ref",
            "anyOf",
            "oneOf",
        },
    )

    if "$ref" in schema:
        reject_keywords(location, schema, {"$ref", "description", "default"})
        return Ref(parse_reference(location, schema["$ref"])), False

    for combinator in ("anyOf", "oneOf"):
        if combinator not in schema:
            continue
        reject_keywords(location, schema, {combinator, "description", "default"})
        alternatives = schema[combinator]
        if not isinstance(alternatives, list) or len(alternatives) != 2:
            raise CodegenError(
                f"unsupported {combinator} at {location}: expected one nullable alternative"
            )
        nulls = [item for item in alternatives if item == {"type": "null"}]
        values = [item for item in alternatives if item != {"type": "null"}]
        if len(nulls) != 1 or len(values) != 1:
            raise CodegenError(
                f"unsupported {combinator} at {location}: expected one nullable alternative"
            )
        parsed, nested_nullable = parse_type(resolver, location, values[0], hint)
        if nested_nullable:
            raise CodegenError(f"unsupported nested nullability at {location}")
        return parsed, True

    declared = schema.get("type")
    if isinstance(declared, list):
        if len(declared) != 2 or declared.count("null") != 1:
            raise CodegenError(f"unsupported schema type union {declared!r} at {location}")
        narrowed = dict(schema)
        narrowed["type"] = [item for item in declared if item != "null"][0]
        parsed, nested_nullable = parse_type(resolver, location, narrowed, hint)
        if nested_nullable:
            raise CodegenError(f"unsupported nested nullability at {location}")
        return parsed, True

    if "enum" in schema:
        values = parse_enum_values(location, schema)
        name = resolver.claim_inline(location, hint)
        return resolver.register_enum(location, name, values), False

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
        lowest, highest = INTEGER_RANGES[integer_format]
        minimum = schema.get("minimum")
        if minimum is not None and (
            type(minimum) is not int or minimum < lowest or minimum > highest
        ):
            raise CodegenError(f"unsupported minimum {minimum!r} at {location}")
        maximum = schema.get("maximum")
        if maximum is not None and (
            type(maximum) is not int or maximum < lowest or maximum > highest
        ):
            raise CodegenError(f"unsupported maximum {maximum!r} at {location}")
        if minimum is not None and maximum is not None and minimum > maximum:
            raise CodegenError(
                f"minimum exceeds maximum at {location}: {minimum!r} > {maximum!r}"
            )
        return Scalar(kotlin), False

    if declared == "number":
        reject_keywords(
            location,
            schema,
            {"type", "format", "minimum", "maximum", "description", "default"},
        )
        number_format = schema.get("format")
        kotlin = NUMBER_FORMATS.get(number_format)
        if kotlin is None:
            raise CodegenError(f"unsupported number format {number_format!r} at {location}")
        minimum = schema.get("minimum")
        maximum = schema.get("maximum")
        for name, bound in (("minimum", minimum), ("maximum", maximum)):
            if bound is not None and (
                isinstance(bound, bool)
                or not isinstance(bound, (int, float))
                or not math.isfinite(bound)
            ):
                raise CodegenError(f"unsupported {name} {bound!r} at {location}")
        if minimum is not None and maximum is not None and minimum > maximum:
            raise CodegenError(
                f"minimum exceeds maximum at {location}: {minimum!r} > {maximum!r}"
            )
        return Scalar(kotlin), False

    if declared == "array":
        reject_keywords(
            location,
            schema,
            {"type", "items", "minItems", "maxItems", "description", "default"},
        )
        items = schema.get("items")
        if items is None:
            raise CodegenError(f"missing array items at {location}")
        item, item_nullable = parse_type(
            resolver, f"{location}[]", items, hint + "Item"
        )
        if item_nullable:
            raise CodegenError(f"unsupported nullable array items at {location}")
        minimum_size = schema.get("minItems")
        maximum_size = schema.get("maxItems")
        for name, bound in (("minItems", minimum_size), ("maxItems", maximum_size)):
            if bound is not None and (
                type(bound) is not int or bound < 0 or bound > 2**31 - 1
            ):
                raise CodegenError(f"unsupported {name} {bound!r} at {location}")
        if (
            minimum_size is not None
            and maximum_size is not None
            and minimum_size > maximum_size
        ):
            raise CodegenError(
                f"minimum exceeds maximum at {location}: {minimum_size!r} > {maximum_size!r}"
            )
        return ArrayOf(item, minimum_size, maximum_size), False

    if declared == "object" or (declared is None and "properties" in schema):
        if "properties" in schema:
            name = resolver.claim_inline(location, hint)
            return resolver.register_object(location, name, schema), False
        reject_keywords(
            location,
            schema,
            {"type", "additionalProperties", "description", "default"},
        )
        additional = schema.get("additionalProperties")
        if additional is None or additional is False:
            raise CodegenError(f"unsupported object schema at {location}")
        if additional is True:
            return MapOf(AnyJson()), False
        value, value_nullable = parse_type(
            resolver, f"{location}.additionalProperties", additional, hint + "Value"
        )
        if value_nullable:
            raise CodegenError(f"unsupported nullable dictionary value at {location}")
        return MapOf(value), False

    if declared is None:
        reject_keywords(location, schema, {"description", "default"})
        return AnyJson(), False

    raise CodegenError(f"unsupported schema type {declared!r} at {location}")


def parse_member(resolver, location, json_name, schema, required, hint):
    parsed, nullable = parse_type(resolver, location, schema, hint)
    return Member(
        json_name=json_name,
        kotlin_name=kotlin_identifier(location, json_name),
        type=parsed,
        required=required,
        nullable=nullable,
    )


def parse_model(resolver, location, name, schema):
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

    order = [property_name for property_name in required] + sorted(
        set(properties) - set(required)
    )
    fields = []
    kotlin_names = {}
    for json_name in order:
        field_location = f"{location}.properties.{json_name}"
        member = parse_member(
            resolver,
            field_location,
            json_name,
            properties[json_name],
            json_name in required,
            name + title_case(camel_name(field_location, json_name)),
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


def parse_method(methods, name, resolver):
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
    description = method.get("description", "")
    if not isinstance(description, str):
        raise CodegenError(f"method description must be a string at {location}")

    parts = name.split(".")
    if any(not part for part in parts):
        raise CodegenError(f"unsupported RPC method name {name!r}")
    camel_parts = [kotlin_identifier(f"{location}.name", part) for part in parts]
    object_name = "".join(title_case(part) for part in camel_parts) + "Rpc"
    function_name = camel_parts[-1]
    object_name, function_name = LEGACY_METHOD_NAMES.get(
        name, (object_name, function_name)
    )
    object_base = object_name[: -len("Rpc")] if object_name.endswith("Rpc") else object_name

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
            resolver,
            f"{location}.params.{param_name}",
            param_name,
            param["schema"],
            required,
            object_base + title_case(camel_name(param_location, param_name)),
        )
        name_key = (name, param_name)
        override_name = PARAM_KOTLIN_NAMES.get(name_key) or CANDIDATE_PARAM_KOTLIN_NAMES.get(name_key)
        if override_name is not None:
            member = replace(member, kotlin_name=override_name)
        if member.kotlin_name in kotlin_names:
            raise CodegenError(f"Kotlin parameter name collides at {location}")
        if member.kotlin_name in RESERVED_METHOD_NAMES:
            raise CodegenError(
                f"schema parameter {member.kotlin_name!r} collides with the generated"
                f" parameter or local {member.kotlin_name!r} at {param_location}"
            )
        kotlin_names[member.kotlin_name] = param_name
        params.append(member)

    result_schema = method["result"]["schema"]
    if isinstance(result_schema, dict) and result_schema.get("$ref") in AUXILIARY_RESULT_REFS:
        reject_keywords(
            f"{location}.result", result_schema, {"$ref", "description"}
        )
        result_type = AnyJson()
    else:
        result_type, nullable = parse_type(
            resolver, f"{location}.result", result_schema, object_base + "Result"
        )
        if not isinstance(result_type, Ref) or nullable:
            raise CodegenError(
                f"unsupported {name} result: expected one component reference"
            )
    return MethodDescriptor(
        json_name=name,
        object_name=object_name,
        function_name=function_name,
        params=tuple(params),
        result_type=result_type,
        description=description,
    )


def collect_descriptors(document, bound_methods):
    methods = {method["name"]: method for method in document.get("methods", [])}
    components = document.get("components", {}).get("schemas", {})
    resolver = Resolver(components)
    descriptors = [parse_method(methods, name, resolver) for name in bound_methods]

    pending = []
    for descriptor in descriptors:
        for param in descriptor.params:
            resolver.references(param.type, pending)
        resolver.references(descriptor.result_type, pending)

    resolved = set()
    while pending:
        name = pending.pop(0)
        if name in resolved:
            continue
        resolved.add(name)
        resolver.declare(name)
        model = resolver.models.get(name)
        if model is not None:
            for field in model.fields:
                resolver.references(field.type, pending)

    return (
        tuple(sorted(descriptors, key=lambda item: item.json_name)),
        tuple(resolver.models[name] for name in sorted(resolver.models)),
        tuple(resolver.enums[name] for name in sorted(resolver.enums)),
    )


def encoder_names(parameter_refs, models, enums):
    """Names reachable from a method parameter, which need an encoder."""
    pending = sorted(parameter_refs)
    names = set(parameter_refs)
    while pending:
        name = pending.pop(0)
        model = models.get(name)
        if model is None:
            continue
        for field in model.fields:
            for type_ in nested_types(field.type):
                if isinstance(type_, Ref) and type_.name not in names:
                    names.add(type_.name)
                    pending.append(type_.name)
    known = set(models) | set(enums)
    return sorted(names & known)


def nested_types(type_):
    yield type_
    if isinstance(type_, ArrayOf):
        yield from nested_types(type_.item)
    elif isinstance(type_, MapOf):
        yield from nested_types(type_.value)


def kotlin_type_text(type_):
    if isinstance(type_, Scalar):
        return type_.kotlin
    if isinstance(type_, ArrayOf):
        return f"List<{kotlin_type_text(type_.item)}>"
    if isinstance(type_, MapOf):
        return f"Map<String, {kotlin_type_text(type_.value)}>"
    if isinstance(type_, AnyJson):
        return "JsonElement"
    if isinstance(type_, Ref):
        return type_.name
    raise CodegenError(f"unsupported Kotlin type {type_!r}")


def member_type_text(model_name, member):
    inner = kotlin_type_text(member.type)
    if (model_name, member.json_name) in LEGACY_OPTIONAL_NULLABLE_STRINGS:
        return "OptionalNullableString"
    if member.required:
        return f"{inner}?" if member.nullable else inner
    return optional_type_text(member, inner)


def optional_type_text(member, inner):
    """Kotlin wrapper for a member that may be omitted, keyed by its nullability."""
    return f"OptionalNullable<{inner}>" if member.nullable else f"Optional<{inner}>"


def optional_decoder_name(member):
    return "optionalNullable" if member.nullable else "optional"


def optional_default(member):
    return "OptionalNullable.Omitted" if member.nullable else "Optional.Omitted"


def has_array_bounds(type_):
    return type_.minimum_size is not None or type_.maximum_size is not None


def array_size_arguments(type_, json_name):
    if not has_array_bounds(type_):
        return None
    minimum = type_.minimum_size or 0
    maximum = type_.maximum_size if type_.maximum_size is not None else 2**31 - 1
    return f"{quoted(json_name)}, {minimum}, {maximum}"


def decode_expression(type_, accessor, json_name):
    if isinstance(type_, Ref):
        return f"{decoder_name(type_.name)}({accessor})"
    if isinstance(type_, AnyJson):
        return accessor
    if isinstance(type_, ArrayOf):
        item = decode_expression(type_.item, "it", json_name)
        arguments = array_size_arguments(type_, json_name) or quoted(json_name)
        return f"{accessor}.requiredArray({arguments}).map {{ {item} }}"
    if isinstance(type_, MapOf):
        item = decode_expression(type_.value, "item", json_name)
        return f"{accessor}.requiredMap({quoted(json_name)}) {{ item -> {item} }}"
    if isinstance(type_, Scalar):
        decoder = SCALAR_DECODERS.get(type_.kotlin)
        if decoder is None:
            raise CodegenError(f"unsupported scalar {type_.kotlin!r}")
        return f"{accessor}.{decoder}({quoted(json_name)})"
    raise CodegenError(f"unsupported Kotlin type {type_!r}")


def encode_expression(type_, expr, json_name):
    if isinstance(type_, Scalar):
        if type_.kotlin == "Double":
            return f"encodedDouble({expr})"
        return f"JsonPrimitive({expr})"
    if isinstance(type_, AnyJson):
        return expr
    if isinstance(type_, Ref):
        return f"{encoder_name(type_.name)}({expr})"
    if isinstance(type_, ArrayOf):
        item = encode_expression(type_.item, "it", json_name)
        arguments = array_size_arguments(type_, json_name)
        if arguments is not None:
            return f"JsonArray({expr}.checkedArraySize({arguments}).map {{ {item} }})"
        return f"buildJsonArray {{ {expr}.forEach {{ add({item}) }} }}"
    if isinstance(type_, MapOf):
        item = encode_expression(type_.value, "item", json_name)
        return f"buildJsonObject {{ {expr}.forEach {{ (key, item) -> put(key, {item}) }} }}"
    raise CodegenError(f"unsupported Kotlin type {type_!r}")


def render_put(indent, json_name, encoded):
    compact = f"{indent}put({json_name}, {encoded})"
    if len(compact) <= MAX_LINE_LENGTH:
        return [compact]
    return [
        f"{indent}put(",
        f"{indent}    {json_name},",
        f"{indent}    {encoded},",
        f"{indent})",
    ]


def render_member_encoding(indent, member, expr):
    json_name = quoted(member.json_name)
    if member.required and not member.nullable:
        encoded = encode_expression(member.type, expr, member.json_name)
        return render_put(indent, json_name, encoded)
    encoded = encode_expression(member.type, "it", member.json_name)
    if member.required:
        return render_put(indent, json_name, f"{expr}?.let {{ {encoded} }} ?: JsonNull")
    compact = f"{indent}{expr}.writeTo({json_name}, this) {{ {encoded} }}"
    if len(compact) <= MAX_LINE_LENGTH:
        return [compact]
    return [
        f"{indent}{expr}.writeTo(",
        f"{indent}    {json_name},",
        f"{indent}    this,",
        f"{indent}) {{",
        f"{indent}    {encoded}",
        f"{indent}}}",
    ]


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
    return f"value.{optional_decoder_name(member)}({json_name}) {{ {inner} }}"


def member_default(model_name, field):
    if field.required:
        return ""
    if (model_name, field.json_name) in LEGACY_OPTIONAL_NULLABLE_STRINGS:
        return " = OptionalNullableString.Omitted"
    if field.nullable:
        return " = OptionalNullable.Omitted"
    return " = Optional.Omitted"


def render_model(model_name, model, redact_string=False):
    lines = [f"public data class {model.kotlin_name}("]
    for field in model.fields:
        lines.append(
            f"    public val {field.kotlin_name}: {member_type_text(model_name, field)}"
            f"{member_default(model_name, field)},"
        )
    lines.append("    public val additionalProperties: Map<String, JsonElement> = emptyMap(),")
    if redact_string:
        lines.extend([
            ") {",
            f'    override fun toString(): String = "{model.kotlin_name}(<redacted>)"',
            "}",
        ])
    else:
        lines.append(")")
    return "\n".join(lines)


def render_enum(enum):
    lines = [f"public sealed interface {enum.kotlin_name} {{"]
    for _, entry in enum.values:
        lines.append(f"    public data object {entry} : {enum.kotlin_name}")
        lines.append("")
    lines.append("    public data class Unknown(")
    lines.append("        public val value: String,")
    lines.append(f"    ) : {enum.kotlin_name}")
    lines.append("}")
    return "\n".join(lines)


def render_enum_decoder(enum, visibility):
    lines = [
        f"{visibility} fun {decoder_name(enum.kotlin_name)}(element: JsonElement): {enum.kotlin_name} {{",
        f"    val word = element.requiredString({quoted(enum.kotlin_name)})",
        "    return when (word) {",
    ]
    for wire_value, entry in enum.values:
        lines.append(f"        {quoted(wire_value)} -> {enum.kotlin_name}.{entry}")
    lines.append(f"        else -> {enum.kotlin_name}.Unknown(word)")
    lines.append("    }")
    lines.append("}")
    return "\n".join(lines)


def render_enum_encoder(enum, visibility):
    lines = [
        f"{visibility} fun {encoder_name(enum.kotlin_name)}(value: {enum.kotlin_name}): JsonElement {{",
        "    val word =",
        "        when (value) {",
    ]
    for wire_value, entry in enum.values:
        lines.append(f"            is {enum.kotlin_name}.{entry} -> {quoted(wire_value)}")
    lines.append(f"            is {enum.kotlin_name}.Unknown -> value.value")
    lines.append("        }")
    lines.append("    return JsonPrimitive(word)")
    lines.append("}")
    return "\n".join(lines)


MAX_LINE_LENGTH = 120


def decoder_name(name):
    """Decode function for one declaration; the full name keeps it injective."""
    return f"decode{name}"


def encoder_name(name):
    return f"encode{name}"


def member_assignment(model_name, field):
    expression = member_decode_expression(model_name, field)
    line = f"        {field.kotlin_name} = {expression},"
    if len(line) <= MAX_LINE_LENGTH:
        return line
    if not field.required and (model_name, field.json_name) not in LEGACY_OPTIONAL_NULLABLE_STRINGS:
        inner = decode_expression(field.type, "it", field.json_name)
        return (
            f"        {field.kotlin_name} =\n"
            f"            value.{optional_decoder_name(field)}({quoted(field.json_name)}) {{\n"
            f"                {inner}\n"
            f"            }},"
        )
    return f"        {field.kotlin_name} =\n            {expression},"


def render_decoder(model, visibility):
    fields = [member_assignment(model.kotlin_name, field) for field in model.fields]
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
        f"{visibility} fun {decoder_name(model.kotlin_name)}(element: JsonElement): {model.kotlin_name} {{\n"
        f"    val value = element.requiredObject({quoted(model.kotlin_name)})\n"
        f"    return {model.kotlin_name}(\n"
        + "\n".join(fields + [additional])
        + "\n    )\n"
        "}"
    )


def render_encoder(model, visibility):
    lines = [
        f"{visibility} fun {encoder_name(model.kotlin_name)}"
        f"(value: {model.kotlin_name}): JsonObject =",
        "    buildJsonObject {",
        "        value.additionalProperties.forEach { (key, item) -> put(key, item) }",
    ]
    for field in model.fields:
        lines.extend(
            render_member_encoding("        ", field, f"value.{field.kotlin_name}")
        )
    lines.append("    }")
    return "\n".join(lines)


def param_type_text(param):
    inner = kotlin_type_text(param.type)
    if param.required:
        return f"{inner}?" if param.nullable else inner
    return optional_type_text(param, inner)


def render_param_encoding(param):
    return render_member_encoding("                ", param, param.kotlin_name)


def render_kdoc(indent, description):
    words = description.split()
    single = f"{indent}/** {' '.join(words)} */"
    if len(single) <= MAX_LINE_LENGTH:
        return [single] if words else []
    lines = [f"{indent}/**"]
    current = f"{indent} *"
    for word in words:
        if len(current) + len(word) + 1 > MAX_LINE_LENGTH and current != f"{indent} *":
            lines.append(current)
            current = f"{indent} *"
        current += f" {word}"
    lines.append(current)
    lines.append(f"{indent} */")
    return lines


def method_kdoc(method):
    if method.json_name in SESSION_RESULT_METHODS:
        description = " ".join(
            [
                method.description,
                "Open a new session with connect; result reads its negotiated reply without another RPC."
                " calls_you, core and features describe a peer core connection.",
            ]
        )
        return render_kdoc("    ", description.strip())
    return render_kdoc("    ", method.description)


def render_session_result_method(method):
    if method.json_name != "hello":
        raise CodegenError(
            f"session result rendering is defined only for hello, not {method.json_name}"
        )
    if not isinstance(method.result_type, Ref):
        raise CodegenError(
            f"session result method {method.json_name} must return one component reference"
        )
    return_type = kotlin_type_text(method.result_type)
    decoder = decoder_name(method.result_type.name)
    decode = f"    public fun decode(element: JsonElement): {return_type} = {decoder}(element)"
    result = f"    public fun result(session: HerdrSession): {return_type} = decode(session.hello)"
    ordered = [param for param in method.params if param.required] + [
        param for param in method.params if not param.required
    ]
    lines = [f"public object {method.object_name} {{", *method_kdoc(method)]
    lines += ["    public suspend fun connect(", "        transport: ByteStreamTransport,"]
    for param in ordered:
        default = "" if param.required else f" = {optional_default(param)}"
        lines.append(f"        {param.kotlin_name}: {param_type_text(param)}{default},")
    lines += [
        "        limits: SessionLimits = SessionLimits(),",
        "    ): HerdrSession {",
        "        val params =",
        "            buildJsonObject {",
    ]
    for param in ordered:
        lines.extend(render_param_encoding(param))
    lines += [
        "            }",
        "        return HerdrSession.connectWithHello(transport, params, limits)",
        "    }",
        "",
        decode,
        "",
        result,
        "}",
    ]
    return "\n".join(lines)


def render_method(method, preview=False):
    if method.json_name in SESSION_RESULT_METHODS:
        return render_session_result_method(method)
    ordered = [param for param in method.params if param.required] + [
        param for param in method.params if not param.required
    ]
    declaration = ["        session: HerdrSession,"]
    for param in ordered:
        default = "" if param.required else f" = {optional_default(param)}"
        declaration.append(
            f"        {param.kotlin_name}: {param_type_text(param)}{default},"
        )
    return_type = kotlin_type_text(method.result_type)
    call = f"session.call({quoted(method.json_name)}{', params' if ordered else ''})"
    if isinstance(method.result_type, Ref):
        body = f"{decoder_name(method.result_type.name)}({call})"
    else:
        body = call
    if not ordered and preview:
        return "\n".join([
            f"public object {method.object_name} {{", *method_kdoc(method),
            f"    public suspend fun {method.function_name}(session: HerdrSession): {return_type} {{",
            f"        requirePreviewMethod(session, {quoted(method.json_name)})",
            f"        return {body}", "    }", "}",
        ])
    if not ordered:
        signature = f"    public suspend fun {method.function_name}(session: HerdrSession): {return_type}"
        single = f"{signature} = {body}"
        if len(single) <= MAX_LINE_LENGTH:
            method_body = single
        elif isinstance(method.result_type, Ref):
            method_body = (
                f"    public suspend fun {method.function_name}"
                f"(session: HerdrSession): {return_type} =\n"
                f"        {decoder_name(method.result_type.name)}(\n"
                f"            {call},\n"
                "        )"
            )
        else:
            method_body = (
                f"    public suspend fun {method.function_name}"
                f"(session: HerdrSession): {return_type} =\n"
                "        session.call(\n"
                f"            {quoted(method.json_name)},\n"
                "        )"
            )
        return "\n".join(
            [
                f"public object {method.object_name} {{",
                *method_kdoc(method),
                method_body,
                "}",
            ]
        )
    lines = [f"public object {method.object_name} {{"]
    lines.extend(method_kdoc(method))
    lines.append(f"    public suspend fun {method.function_name}(")
    lines.extend(declaration)
    lines.append(f"    ): {return_type} {{")
    if preview:
        lines.append(f"        requirePreviewMethod(session, {quoted(method.json_name)})")
    lines.append("        val params =")
    lines.append("            buildJsonObject {")
    for param in ordered:
        lines.extend(render_param_encoding(param))
    lines.append("            }")
    returned = f"        return {body}"
    if len(returned) <= MAX_LINE_LENGTH:
        lines.append(returned)
    else:
        lines.append("        return")
        lines.append(f"            {body}")
    lines.append("    }")
    lines.append("}")
    return "\n".join(lines)


OPTIONAL_DECLARATIONS = '''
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

/** Distinguishes omission from a supplied value for optional non-nullable fields. */
public sealed interface Optional<out T> {
    public data object Omitted : Optional<Nothing>

    public data class Value<T>(
        public val value: T,
    ) : Optional<T>
}

'''
RUNTIME_HELPERS = '''__WRITE_NULLABLE__ inline fun <T> OptionalNullable<T>.writeTo(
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

__WRITE_OPTIONAL__ inline fun <T> Optional<T>.writeTo(
    name: String,
    builder: JsonObjectBuilder,
    encode: (T) -> JsonElement,
) {
    when (this) {
        is Optional.Omitted -> Unit
        is Optional.Value -> builder.put(name, encode(value))
    }
}

private fun JsonObject.requiredValue(name: String): JsonElement =
    get(name) ?: throw IllegalArgumentException("Missing required field '$name'")

private fun JsonElement.requiredObject(name: String): JsonObject =
    this as? JsonObject ?: throw IllegalArgumentException("Expected object for '$name'")

private fun JsonElement.requiredArray(
    name: String,
    minimumSize: Int = 0,
    maximumSize: Int = Int.MAX_VALUE,
): List<JsonElement> {
    val array = this as? JsonArray ?: throw IllegalArgumentException("Expected array for '$name'")
    return array.checkedArraySize(name, minimumSize, maximumSize)
}

__CHECK_ARRAY_SIZE__ fun <T> List<T>.checkedArraySize(
    name: String,
    minimumSize: Int,
    maximumSize: Int,
): List<T> {
    require(size in minimumSize..maximumSize) {
        "Expected $minimumSize..$maximumSize items for '$name'"
    }
    return this
}

private fun <T> JsonElement.requiredMap(
    name: String,
    decode: (JsonElement) -> T,
): Map<String, T> = requiredObject(name).mapValues { (_, item) -> decode(item) }

private fun <T> JsonObject.optionalNullable(
    name: String,
    decode: (JsonElement) -> T,
): OptionalNullable<T> =
    when (val element = this[name]) {
        null -> OptionalNullable.Omitted
        JsonNull -> OptionalNullable.Null
        else -> OptionalNullable.Value(decode(element))
    }

private fun <T> JsonObject.optional(
    name: String,
    decode: (JsonElement) -> T,
): Optional<T> =
    when (val element = this[name]) {
        null -> Optional.Omitted
        JsonNull -> throw IllegalArgumentException("Expected a value for '$name', not null")
        else -> Optional.Value(decode(element))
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

__ENCODE_DOUBLE__ fun encodedDouble(value: Double): JsonPrimitive {
    require(value.isFinite()) { "Expected a finite number, got $value" }
    return JsonPrimitive(value)
}

private fun JsonElement.requiredDouble(name: String): Double {
    val value = jsonPrimitive
    require(!value.isString) { "Expected number for '$name'" }
    val parsed = value.content.toDoubleOrNull()
    require(parsed != null && parsed.isFinite()) { "Invalid number for '$name'" }
    return parsed
}

private fun JsonElement.requiredInt(name: String): Int {
    val value = jsonPrimitive
    require(!value.isString) { "Expected signed integer for '$name'" }
    return value.content.toSignedIntegerOrNull()
        ?: throw IllegalArgumentException("Invalid signed integer for '$name'")
}

private fun JsonElement.requiredUShort(name: String): UShort {
    val value = requiredULong(name)
    require(value <= UShort.MAX_VALUE.toULong()) { "Unsigned integer is out of range for '$name'" }
    return value.toUShort()
}

private fun JsonElement.requiredUByte(name: String): UByte {
    val value = requiredULong(name)
    require(value <= UByte.MAX_VALUE.toULong()) { "Unsigned integer is out of range for '$name'" }
    return value.toUByte()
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

private const val INT32_MINIMUM_MAGNITUDE = 2147483648uL
private const val INT32_MAXIMUM_MAGNITUDE = 2147483647uL

private fun String.toSignedIntegerOrNull(): Int? {
    val negative = startsWith('-')
    val limit = if (negative) INT32_MINIMUM_MAGNITUDE else INT32_MAXIMUM_MAGNITUDE
    return (if (negative) drop(1) else this)
        .toUnsignedIntegerOrNull()
        ?.takeIf { it <= limit }
        ?.let { if (negative) -(it.toLong()).toInt() else it.toInt() }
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
__BOUND__
@file:Suppress("LongMethod", "LongParameterList", "TooManyFunctions")
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package jp.ydog.herdr.kt.rpc.generated"""

SESSION_IMPORTS = """import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.SessionLimits
import jp.ydog.herdr.kt.transport.ByteStreamTransport"""

WIRE_IMPORTS = """import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put"""


def wrap_comment(prefix, items):
    """Wrap a comma-separated list in comment lines no longer than the limit."""
    lines = []
    current = prefix
    for index, item in enumerate(items):
        piece = item + (", " if index < len(items) - 1 else ".")
        if len(current) + len(piece) > MAX_LINE_LENGTH and current != prefix:
            lines.append(current.rstrip())
            current = "//   " + piece
        else:
            current += piece
    lines.append(current.rstrip())
    return "\n".join(lines)


def assert_complete_coverage(document):
    names = {method["name"] for method in document.get("methods", [])}
    bound = set(BOUND_METHODS)
    unbound = set(UNBOUND_METHODS)
    overlap = bound & unbound
    if overlap:
        raise CodegenError(
            f"RPC method(s) cannot be both bound and unbound: {sorted(overlap)}"
        )
    missing = names - bound - unbound
    if missing:
        raise CodegenError(f"RPC method(s) have no typed outcome: {sorted(missing)}")
    unknown = (bound | unbound) - names
    if unknown:
        raise CodegenError(
            f"declared RPC method(s) are not in the schema: {sorted(unknown)}"
        )
    if not set(UNBOUND_METHODS) <= set(REFUSED_RAW_CALLS):
        raise CodegenError("every unbound RPC method must refuse a raw call")
    for table, label in ((UNBOUND_METHODS, "unbound"), (REFUSED_RAW_CALLS, "refused")):
        for method, reason in table.items():
            if method not in names:
                raise CodegenError(f"{label} RPC method {method!r} is not in the schema")
            if not reason.strip():
                raise CodegenError(f"{label} RPC method {method!r} needs a reason")
    methods = {method["name"]: method for method in document.get("methods", [])}
    for (method, wire_name), kotlin_name in PARAM_KOTLIN_NAMES.items():
        if method not in methods:
            raise CodegenError(f"parameter name override names missing method {method!r}")
        param_names = {param["name"] for param in methods[method].get("params", [])}
        if wire_name not in param_names:
            raise CodegenError(
                f"parameter name override names missing {method!r} parameter {wire_name!r}"
            )
        if kotlin_name in param_names:
            raise CodegenError(
                f"parameter name override {kotlin_name!r} renames another {method!r} parameter"
            )


def render_unsupported_methods():
    lines = [
        "/** Methods whose direct session call is refused, with the reported reason. */",
        "public object UnsupportedRpcMethods {",
        "    public val reasons: Map<String, String> =",
        "        mapOf(",
    ]
    for method in sorted(REFUSED_RAW_CALLS):
        lines.append(f"            {quoted(method)} to {quoted(REFUSED_RAW_CALLS[method])},")
    lines.extend(["        )", "}"])
    return "\n".join(lines)


PREVIEW_REDACTED_MODELS = frozenset({"NetworkInviteResult", "NetworkLoginStartResult"})


def render_wire_parts(methods, models, enums, parameter_types, preview=False):
    parameter_refs = {type_.name for type_ in parameter_types if isinstance(type_, Ref)}
    models_by_name = {model.kotlin_name: model for model in models}
    enums_by_name = {enum.kotlin_name: enum for enum in enums}
    shared_decoders = INTERNAL_DECODERS | {
        method.result_type.name
        for method in methods
        if not preview and isinstance(method.result_type, Ref)
    }
    # FACTS frames encode the same Display object as terminal.attach.
    shared_encoders = parameter_refs | {"Display"}
    declarations = [render_enum(enum) for enum in enums]
    declarations.extend(
        render_model(model.kotlin_name, model, preview and model.kotlin_name in PREVIEW_REDACTED_MODELS)
        for model in models
    )
    codecs = [
        render_decoder(model, "internal" if model.kotlin_name in shared_decoders else "private")
        for model in models
    ]
    codecs.extend(
        render_enum_decoder(enum, "internal" if enum.kotlin_name in shared_decoders else "private")
        for enum in enums
    )
    for name in encoder_names(parameter_refs, models_by_name, enums_by_name):
        visibility = "internal" if name in shared_encoders else "private"
        if name in models_by_name:
            codecs.append(render_encoder(models_by_name[name], "internal" if preview else visibility))
        elif name in enums_by_name:
            codecs.append(render_enum_encoder(enums_by_name[name], "private" if preview else visibility))
    return declarations, codecs


def render_source(*parts):
    source = "\n\n".join(part.strip("\n") for part in parts) + "\n"
    for number, line in enumerate(source.splitlines(), start=1):
        if len(line) > MAX_LINE_LENGTH:
            raise CodegenError(
                f"generated Kotlin line {number} exceeds {MAX_LINE_LENGTH} columns: {line.strip()!r}"
            )
    return source


def call_parameters(methods):
    params = [param for method in methods for param in method.params]
    types = [type_ for param in params for type_ in nested_types(param.type)]
    return params, types


def render_runtime_helpers(params=(), types=()):
    optional_nullability = {param.nullable for param in params if not param.required}
    source = RUNTIME_HELPERS
    for marker, shared in (
        ("__WRITE_NULLABLE__", True in optional_nullability),
        ("__WRITE_OPTIONAL__", False in optional_nullability),
        ("__CHECK_ARRAY_SIZE__", any(isinstance(type_, ArrayOf) and has_array_bounds(type_) for type_ in types)),
        ("__ENCODE_DOUBLE__", Scalar("Double") in types),
    ):
        source = source.replace(marker, "internal" if shared else "private")
    return source


def render_pinned_source(header, imports, *parts):
    identifiers = set(re.findall(r"\b\w+\b", "\n".join(parts)))
    used_imports = "\n".join(line for line in imports.splitlines() if line.rsplit(".", 1)[-1] in identifiers)
    return render_source(f"{header}\n\n{used_imports}", *parts)


def generate_kotlin_bindings(document, bound_methods=BOUND_METHODS):
    methods, models, enums = collect_descriptors(document, bound_methods)
    params, types = call_parameters(methods)
    header = (
        HEADER.replace("__VERSION__", GENERATOR_VERSION)
        .replace("__SHA256__", document["schema_sha256"])
        .replace(
            "__BOUND__",
            wrap_comment(
                "// Bound methods: ", [method.json_name for method in methods]
            ),
        )
    )
    declarations, codecs = render_wire_parts(methods, models, enums, types)
    helpers = render_runtime_helpers(params, types)
    wire = render_pinned_source(
        header, WIRE_IMPORTS, OPTIONAL_DECLARATIONS + helpers,
        *declarations, render_unsupported_methods(), *codecs,
    )
    calls = render_pinned_source(
        header, f"{SESSION_IMPORTS}\n{WIRE_IMPORTS}",
        *(render_method(method) for method in methods),
    )
    return wire, calls


def generate_preview_bindings(document):
    methods, models, enums = collect_descriptors(document, PREVIEW_METHODS)
    header = (f"{HEADER}\n\n{SESSION_IMPORTS}\n{WIRE_IMPORTS}".replace("__VERSION__", GENERATOR_VERSION)
              .replace("__SHA256__", document["schema_sha256"])
              .replace("__BOUND__", wrap_comment("// Preview methods: ", PREVIEW_METHODS))
              .replace("jp.ydog.herdr.kt.rpc.generated", "jp.ydog.herdr.kt.rpc.preview"))
    header = header.replace(
        "import jp.ydog.herdr.kt.session.HerdrSession",
        """import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.OptionalNullableString
import jp.ydog.herdr.kt.session.HerdrSession""",
    ).replace(
        "import jp.ydog.herdr.kt.session.SessionLimits",
        "import jp.ydog.herdr.kt.session.SessionLimits\nimport jp.ydog.herdr.kt.session.UnsupportedRpcMethodException",
    )
    preview_api = '''
/**
 * Unreleased Core management RPCs. Their schema and behavior can change without notice.
 * Opt in with `@OptIn(PreviewManagementRpc::class)` before calling a preview RPC.
 * Availability requires the method in the session's hello response; it is not a support guarantee.
 */
@RequiresOptIn(level = RequiresOptIn.Level.ERROR)
public annotation class PreviewManagementRpc

private fun requirePreviewMethod(
    session: HerdrSession,
    method: String,
) {
    if (method !in HelloRpc.result(session).methods) {
        throw UnsupportedRpcMethodException(method, "$method was not advertised by hello")
    }
}
'''
    _, types = call_parameters(methods)
    declarations, codecs = render_wire_parts(methods, models, enums, types, preview=True)
    return render_source(
        header, render_runtime_helpers().rstrip() + "\n" + preview_api, *declarations,
        *("@PreviewManagementRpc\n" + render_method(method, preview=True) for method in methods),
        *codecs,
    )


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
    parser.add_argument("--kotlin-output", type=Path, help="wire declarations path; also emits sibling RpcCalls.kt")
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--preview", action="store_true")
    args = parser.parse_args(argv)

    try:
        if args.preview:
            schema = ROOT / "schema/preview/hc.openrpc.json"
            lock = ROOT / "schema/preview/source.lock"
            output = ROOT / "src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/preview/ManagementRpc.kt"
            source = generate_preview_bindings(generate_manifest(schema, lock))
            if args.check:
                if output.read_text(encoding="utf-8") != source:
                    raise CodegenError(f"generated preview bindings are stale: {output}")
            else:
                output.parent.mkdir(parents=True, exist_ok=True)
                output.write_text(source, encoding="utf-8", newline="\n")
            return 0
        manifest = generate_manifest(args.schema, args.lock)
        if args.schema.resolve() == PINNED_SCHEMA.resolve():
            assert_complete_coverage(manifest)
        expected = render_manifest(manifest)
        kotlin_outputs = ()
        if args.kotlin_output:
            calls_path = args.kotlin_output.with_name("RpcCalls.kt")
            paths = (args.output, args.kotlin_output, calls_path)
            if len({path.resolve() for path in paths}) != len(paths):
                raise CodegenError(f"generated output paths must be distinct: {', '.join(map(str, paths))}")
            wire, calls = generate_kotlin_bindings(manifest)
            kotlin_outputs = ((args.kotlin_output, wire), (calls_path, calls))
        if args.check:
            try:
                actual = args.output.read_bytes()
            except FileNotFoundError as error:
                raise CodegenError(f"generated contract manifest is missing: {args.output}") from error
            if actual != expected:
                raise CodegenError(f"generated contract manifest is stale: {args.output}")
            for path, source in kotlin_outputs:
                try:
                    actual_kotlin = path.read_text(encoding="utf-8")
                except FileNotFoundError as error:
                    raise CodegenError(f"generated Kotlin bindings are missing: {path}") from error
                if actual_kotlin != source:
                    raise CodegenError(f"generated Kotlin bindings are stale: {path}")
        else:
            args.output.parent.mkdir(parents=True, exist_ok=True)
            args.output.write_bytes(expected)
            for path, source in kotlin_outputs:
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(source, encoding="utf-8", newline="\n")
    except (CodegenError, OSError) as error:
        print(error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
