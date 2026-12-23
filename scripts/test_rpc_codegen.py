import hashlib
import json
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
GENERATOR = ROOT / "scripts" / "rpc_codegen.py"
SCHEMA_SHA256 = "bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8"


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


def load_generator_module():
    import importlib.util

    spec = importlib.util.spec_from_file_location("rpc_codegen_module", GENERATOR)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


SAMPLE_METHOD = {
    "name": "sample.get",
    "paramStructure": "by-name",
    "params": [{"name": "name", "required": True, "schema": {"type": "string"}}],
    "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
}


def descriptor_document(schemas, methods):
    return {
        "schema_sha256": "0" * 64,
        "components": {"schemas": schemas},
        "methods": methods,
    }


def render_fixture(generator, document, *bound_methods):
    wire, calls = generator.generate_kotlin_bindings(document, *bound_methods)
    return wire + calls


class RpcCodegenTest(unittest.TestCase):
    def test_preview_renders_only_the_eleven_management_methods(self):
        generator = load_generator_module()
        schema = (ROOT / "schema/preview/hc.openrpc.json").read_bytes()
        document = json.loads(schema)
        document["schema_sha256"] = hashlib.sha256(schema).hexdigest()
        source = generator.generate_preview_bindings(document)
        names = re.findall(r'session\.call\("([^"]+)"', source)
        self.assertCountEqual(names, [
            "machine.access", "machine.block", "network.invite.cancel",
            "network.invite.create", "network.invite.list", "network.leave",
            "network.login.cancel", "network.login.start", "network.login.wait",
            "network.relays", "network.status",
        ])
        self.assertNotIn('session.call("stream.', source)

    def test_generates_lossless_deterministic_contract_manifest(self):
        schema = {
            "openrpc": "1.3.2",
            "info": {"version": "0.1.23", "title": "Independent fixture"},
            "components": {
                "schemas": {
                    "Context": {
                        "type": "object",
                        "properties": {"token": {"type": "string"}},
                        "required": ["token"],
                    }
                }
            },
            "methods": [
                {
                    "name": "sample.echo",
                    "paramStructure": "by-name",
                    "params": [
                        {
                            "name": "text",
                            "required": True,
                            "schema": {"type": "string", "minLength": 1},
                        },
                        {
                            "name": "context",
                            "required": False,
                            "schema": {
                                "anyOf": [
                                    {"$ref": "#/components/schemas/Context"},
                                    {"type": "null"},
                                ]
                            },
                        },
                    ],
                    "result": {
                        "name": "echoed",
                        "schema": {"type": ["string", "null"]},
                    },
                }
            ],
        }
        expected = {
            "generator_version": "0.7.0",
            "schema_sha256": hashlib.sha256(json.dumps(schema).encode()).hexdigest(),
            "openrpc": "1.3.2",
            "info": {"version": "0.1.23", "title": "Independent fixture"},
            "components": schema["components"],
            "methods": [
                {
                    "name": "sample.echo",
                    "paramStructure": "by-name",
                    "params": [
                        {
                            "name": "text",
                            "required": True,
                            "schema": {"type": "string", "minLength": 1},
                        },
                        {
                            "name": "context",
                            "required": False,
                            "schema": {
                                "anyOf": [
                                    {"$ref": "#/components/schemas/Context"},
                                    {"type": "null"},
                                ]
                            },
                        },
                    ],
                    "result": {
                        "name": "echoed",
                        "schema": {"type": ["string", "null"]},
                    },
                }
            ],
        }
        with tempfile.TemporaryDirectory() as directory:
            schema_path = Path(directory) / "schema.json"
            lock_path = Path(directory) / "upstream.lock"
            output_path = Path(directory) / "contracts.json"
            schema_path.write_text(json.dumps(schema), encoding="utf-8")
            digest = hashlib.sha256(schema_path.read_bytes()).hexdigest()
            lock_path.write_text(f"core:\n  schema:\n    sha256: {digest}\n", encoding="utf-8")

            first = self.run_generator(schema_path, lock_path, output_path)
            self.assertEqual(first.returncode, 0, first.stderr)
            expected_bytes = (json.dumps(expected, indent=2, ensure_ascii=False, sort_keys=True) + "\n").encode()
            self.assertEqual(output_path.read_bytes(), expected_bytes)
            checked = self.run_generator(schema_path, lock_path, output_path, check=True)
            self.assertEqual(checked.returncode, 0, checked.stderr)

            second = self.run_generator(schema_path, lock_path, output_path)
            self.assertEqual(second.returncode, 0, second.stderr)
            self.assertEqual(output_path.read_bytes(), expected_bytes)

    def test_rejects_nonstandard_json_constants(self):
        for constant in (b"NaN", b"Infinity", b"-Infinity"):
            with self.subTest(constant=constant):
                schema = (
                    b'{"methods":[{"name":"sample","params":[],"result":'
                    b'{"schema":{"maximum":' + constant + b"}}}] }"
                )
                result = self.run_with_schema_bytes(schema)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("non-standard JSON constant", result.stderr)

    def test_rejects_duplicate_json_object_keys(self):
        schema = (
            b'{"methods":[{"name":"first","name":"second","params":[],'
            b'"result":{"schema":{}}}]}'
        )
        result = self.run_with_schema_bytes(schema)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("duplicate JSON object key: name", result.stderr)

    def test_json_comparison_distinguishes_booleans_from_numbers(self):
        self.assertFalse(json_values_equal(False, 0))
        self.assertFalse(json_values_equal(True, 1))
        self.assertTrue(json_values_equal({"minimum": 0}, {"minimum": 0}))

        pinned = {"minimum": 0}
        corrupted = {"minimum": False}
        self.assertFalse(json_values_equal(corrupted, pinned))

    def test_rejects_duplicate_methods_instead_of_emitting_ambiguous_bindings(self):
        schema = {
            "methods": [
                {"name": "same", "params": [], "result": {"schema": {}}},
                {"name": "same", "params": [], "result": {"schema": {}}},
            ]
        }
        result = self.run_with_documents(schema)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("duplicate RPC method name: same", result.stderr)

    def test_rejects_empty_inventory_and_unknown_document_fields(self):
        empty = self.run_with_documents({"methods": []})
        self.assertNotEqual(empty.returncode, 0)
        self.assertIn("non-empty methods array", empty.stderr)

        unknown = self.run_with_documents({"methods": [], "futureField": True})
        self.assertNotEqual(unknown.returncode, 0)
        self.assertIn("unrecognized OpenRPC document fields: futureField", unknown.stderr)

    def test_check_mode_rejects_crlf_manifest(self):
        schema = {
            "methods": [{"name": "sample", "params": [], "result": {"schema": {}}}]
        }
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        schema_path = Path(directory.name) / "schema.json"
        lock_path = Path(directory.name) / "upstream.lock"
        output_path = Path(directory.name) / "contracts.json"
        schema_path.write_text(json.dumps(schema), encoding="utf-8")
        digest = hashlib.sha256(schema_path.read_bytes()).hexdigest()
        lock_path.write_text(f"core:\n  schema:\n    sha256: {digest}\n", encoding="utf-8")

        generated = self.run_generator(schema_path, lock_path, output_path)
        self.assertEqual(generated.returncode, 0, generated.stderr)
        output_path.write_bytes(output_path.read_bytes().replace(b"\n", b"\r\n"))

        result = self.run_generator(schema_path, lock_path, output_path, check=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("generated contract manifest is stale", result.stderr)

    def test_rejects_lossy_decimal_numbers(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        schema_path = Path(directory.name) / "schema.json"
        lock_path = Path(directory.name) / "upstream.lock"
        output_path = Path(directory.name) / "contracts.json"
        schema_bytes = (
            b'{"methods":[{"name":"sample","params":[],"result":'
            b'{"schema":{"maximum":0.10000000000000001}}}]}'
        )
        schema_path.write_bytes(schema_bytes)
        digest = hashlib.sha256(schema_bytes).hexdigest()
        lock_path.write_text(f"core:\n  schema:\n    sha256: {digest}\n", encoding="utf-8")

        result = self.run_generator(schema_path, lock_path, output_path)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("cannot be represented without precision loss", result.stderr)

    def test_check_mode_rejects_a_stale_generated_manifest(self):
        schema = {
            "methods": [{"name": "sample", "params": [], "result": {"schema": {}}}]
        }
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        schema_path = Path(directory.name) / "schema.json"
        lock_path = Path(directory.name) / "upstream.lock"
        output_path = Path(directory.name) / "contracts.json"
        schema_path.write_text(json.dumps(schema), encoding="utf-8")
        digest = hashlib.sha256(schema_path.read_bytes()).hexdigest()
        lock_path.write_text(f"core:\n  schema:\n    sha256: {digest}\n", encoding="utf-8")
        output_path.write_text("stale\n", encoding="utf-8")

        result = self.run_generator(schema_path, lock_path, output_path, check=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("generated contract manifest is stale", result.stderr)

    def test_check_mode_rejects_a_missing_generated_manifest(self):
        schema = {
            "methods": [{"name": "sample", "params": [], "result": {"schema": {}}}]
        }
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        schema_path = Path(directory.name) / "schema.json"
        lock_path = Path(directory.name) / "upstream.lock"
        output_path = Path(directory.name) / "contracts.json"
        schema_path.write_text(json.dumps(schema), encoding="utf-8")
        digest = hashlib.sha256(schema_path.read_bytes()).hexdigest()
        lock_path.write_text(f"core:\n  schema:\n    sha256: {digest}\n", encoding="utf-8")

        result = self.run_generator(schema_path, lock_path, output_path, check=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("generated contract manifest is missing", result.stderr)

    def test_schema_pin_must_match_the_core_section(self):
        schema = {
            "methods": [{"name": "sample", "params": [], "result": {"schema": {}}}]
        }
        encoded_schema = json.dumps(schema).encode()
        matching_non_core_lock_entry = (
            "herdr_app:\n"
            f"  schema:\n    sha256: {hashlib.sha256(encoded_schema).hexdigest()}\n"
            "core:\n"
            f"  schema:\n    sha256: {'f' * 64}\n"
        )
        result = self.run_with_documents(schema, lock_text=matching_non_core_lock_entry)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("does not match upstream.lock", result.stderr)

    def test_core_pin_accepts_yaml_comments(self):
        schema = {
            "methods": [{"name": "sample", "params": [], "result": {"schema": {}}}]
        }
        digest = hashlib.sha256(json.dumps(schema).encode()).hexdigest()
        lock_text = (
            "core: # core section\n"
            "# pinned contract\n"
            "  schema: # schema section\n"
            f"    sha256: {digest} # pinned digest\n"
        )

        result = self.run_with_documents(schema, lock_text=lock_text)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_core_schema_digest_is_not_read_from_nested_flow_mapping(self):
        schema = {
            "methods": [{"name": "sample", "params": [], "result": {"schema": {}}}]
        }
        digest = hashlib.sha256(json.dumps(schema).encode()).hexdigest()
        lock_text = (
            "core:\n"
            "  schema:\n"
            "    previous: {\n"
            f"    sha256: {digest}\n"
            "    }\n"
        )

        result = self.run_with_documents(schema, lock_text=lock_text)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Core schema SHA-256 is missing", result.stderr)

    def test_core_schema_pin_does_not_match_other_sections(self):
        schema = {
            "methods": [{"name": "sample", "params": [], "result": {"schema": {}}}]
        }
        digest = hashlib.sha256(json.dumps(schema).encode()).hexdigest()
        locks = {
            "core.wire_spec": (
                "core:\n"
                "  wire_spec:\n"
                f"    sha256: {digest}\n"
            ),
            "herdr_app.schema": (
                "core:\n"
                "herdr_app:\n"
                "  schema:\n"
                f"    sha256: {digest}\n"
            ),
        }

        for section, lock_text in locks.items():
            with self.subTest(section=section):
                result = self.run_with_documents(schema, lock_text=lock_text)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("Core schema SHA-256 is missing", result.stderr)

    def test_rejects_duplicate_yaml_lock_keys(self):
        schema = {
            "methods": [{"name": "sample", "params": [], "result": {"schema": {}}}]
        }
        digest = hashlib.sha256(json.dumps(schema).encode()).hexdigest()
        lock_text = (
            "core:\n"
            "  schema:\n"
            f"    sha256: {digest}\n"
            f"    sha256: {digest}\n"
        )

        result = self.run_with_documents(schema, lock_text=lock_text)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("duplicate key 'sha256'", result.stderr)

    def test_rejects_nonstandard_yaml_collection_tags(self):
        schema = {
            "methods": [{"name": "sample", "params": [], "result": {"schema": {}}}]
        }
        digest = hashlib.sha256(json.dumps(schema).encode()).hexdigest()
        lock_text = (
            "core:\n"
            "  schema:\n"
            f"    sha256: {digest}\n"
            "extra: !!set {a: null, a: null}\n"
        )

        result = self.run_with_documents(schema, lock_text=lock_text)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("unsupported YAML collection tag", result.stderr)

    def test_rejects_collection_tags_on_the_wrong_node_type(self):
        schema = {
            "methods": [{"name": "sample", "params": [], "result": {"schema": {}}}]
        }
        digest = hashlib.sha256(json.dumps(schema).encode()).hexdigest()
        for tagged_collection in ("extra: !!map []", "extra: !!seq {}"):
            with self.subTest(tagged_collection=tagged_collection):
                lock_text = (
                    "core:\n"
                    "  schema:\n"
                    f"    sha256: {digest}\n"
                    f"{tagged_collection}\n"
                )
                result = self.run_with_documents(schema, lock_text=lock_text)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("unsupported YAML collection tag", result.stderr)

    def test_yaml_tag_errors_include_lock_file_diagnostic(self):
        schema = {
            "methods": [{"name": "sample", "params": [], "result": {"schema": {}}}]
        }
        digest = hashlib.sha256(json.dumps(schema).encode()).hexdigest()
        bad_values = (
            "retrieval_date: !!timestamp unknown",
            "extra: !!bool maybe",
        )
        for invalid_field in bad_values:
            with self.subTest(invalid_field=invalid_field):
                lock_text = (
                    "core:\n"
                    "  schema:\n"
                    f"    sha256: {digest}\n"
                    f"{invalid_field}\n"
                )
                result = self.run_with_documents(schema, lock_text=lock_text)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("invalid upstream lock", result.stderr)
                self.assertIn("upstream.lock", result.stderr)
                self.assertNotIn("Traceback", result.stderr)

    def test_yaml_nesting_errors_include_lock_file_diagnostic(self):
        schema = {
            "methods": [{"name": "sample", "params": [], "result": {"schema": {}}}]
        }
        digest = hashlib.sha256(json.dumps(schema).encode()).hexdigest()
        nested = "[" * 400 + "0" + "]" * 400
        lock_text = (
            "core:\n"
            "  schema:\n"
            f"    sha256: {digest}\n"
            f"extra: {nested}\n"
        )

        result = self.run_with_documents(schema, lock_text=lock_text)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("upstream lock nesting exceeds parser limit", result.stderr)
        self.assertIn("upstream.lock", result.stderr)
        self.assertNotIn("Traceback", result.stderr)

    def test_rejects_input_that_disagrees_with_the_upstream_pin(self):
        schema = {
            "methods": [{"name": "sample", "params": [], "result": {"schema": {}}}]
        }
        result = self.run_with_documents(schema, lock_text="core:\n  schema:\n    sha256: " + "f" * 64 + "\n")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("does not match upstream.lock", result.stderr)

    def test_generates_and_checks_schema_backed_kotlin_binding(self):
        with tempfile.TemporaryDirectory() as directory:
            output_path = Path(directory) / "contracts.json"
            kotlin_path = Path(directory) / "TemplatesRpc.kt"
            args = (ROOT / "schema" / "hc.openrpc.json", ROOT / "upstream.lock", output_path)
            first = self.run_generator(*args, kotlin_output=kotlin_path)
            self.assertEqual(first.returncode, 0, first.stderr)
            calls_path = kotlin_path.with_name("RpcCalls.kt")
            self.assertTrue(calls_path.is_file(), "--kotlin-output must write sibling RpcCalls.kt")
            wire = kotlin_path.read_bytes()
            calls = calls_path.read_bytes()
            for source in (wire, calls):
                self.assertIn(b"package jp.ydog.herdr.kt.rpc.generated\n", source)
            self.assertNotRegex(wire, rb"(?m)^import jp\.ydog\.herdr\.kt\.(session|transport)\.")
            self.assertNotRegex(wire, rb"\b(HerdrSession|SessionLimits|ByteStreamTransport)\b|session\.call\(")
            self.assertEqual(re.findall(rb"(?m)^public object (\w+)", wire), [b"UnsupportedRpcMethods"])
            self.assertIn(b"internal fun decodeHelloResult(", wire)
            self.assertIn(b"private fun decodeTemplateInfo(", wire)
            for name in (b"StatusResult", b"DocGetResult", b"FileReadResult", b"FileResult"):
                self.assertIn(b"public data class " + name, wire)
            self.assertIn(b"public sealed interface OptionalNullable", wire)
            self.assertNotIn(b"public data class ", calls)
            for owner in (b"TemplatesRpc", b"ServerStatusRpc", b"DocGetRpc", b"FileReadRpc", b"FileWriteRpc", b"HelloRpc"):
                self.assertIn(b"public object " + owner, calls)
            self.assertIn(b"public suspend fun status", calls)
            self.assertIn(b"public suspend fun list", calls)
            self.assertIn(b'session.call("templates.list")', calls)
            self.assertIn(b'session.call("file.read", params)', calls)
            self.assertIn(b'limit.writeTo("limit", this)', calls)

            clean = self.run_generator(*args, kotlin_output=kotlin_path, check=True)
            self.assertEqual(clean.returncode, 0, clean.stderr)
            second = self.run_generator(*args, kotlin_output=kotlin_path)
            self.assertEqual(second.returncode, 0, second.stderr)
            self.assertEqual(kotlin_path.read_bytes(), wire)
            self.assertEqual(calls_path.read_bytes(), calls)

            for path, expected in ((kotlin_path, wire), (calls_path, calls)):
                with self.subTest(path=path.name):
                    path.write_text("stale\n", encoding="utf-8")
                    stale = self.run_generator(*args, kotlin_output=kotlin_path, check=True)
                    self.assertNotEqual(stale.returncode, 0)
                    self.assertIn(f"generated Kotlin bindings are stale: {path}", stale.stderr)
                    path.unlink()
                    missing = self.run_generator(*args, kotlin_output=kotlin_path, check=True)
                    self.assertNotEqual(missing.returncode, 0)
                    self.assertIn(f"generated Kotlin bindings are missing: {path}", missing.stderr)
                    path.write_bytes(expected)

    def test_rejects_colliding_output_paths_without_creating_files(self):
        for manifest_name, wire_name in (
            ("RpcCalls.kt", "TemplatesRpc.kt"),
            ("TemplatesRpc.kt", "TemplatesRpc.kt"),
            ("contracts.json", "RpcCalls.kt"),
            ("alias/RpcCalls.kt", "TemplatesRpc.kt"),
        ):
            with self.subTest(manifest=manifest_name, wire=wire_name), tempfile.TemporaryDirectory() as directory:
                parent = Path(directory)
                (parent / "alias").symlink_to(parent, target_is_directory=True)
                result = self.run_generator(
                    ROOT / "schema/hc.openrpc.json", ROOT / "upstream.lock",
                    parent / manifest_name, kotlin_output=parent / wire_name,
                )
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("generated output paths must be distinct", result.stderr)
                self.assertCountEqual([path.name for path in parent.iterdir()], ["alias"])

    def test_renders_models_and_methods_from_schema_descriptors(self):
        module = load_generator_module()
        document = descriptor_document(
            schemas={
                "Inner": {
                    "type": "object",
                    "properties": {"text": {"type": "string"}},
                    "required": ["text"],
                },
                "SamplePayload": {
                    "type": "object",
                    "properties": {
                        "count": {"type": "integer", "format": "uint64", "minimum": 0},
                        "flag": {"type": "boolean"},
                        "items": {"type": "array", "items": {"$ref": "#/components/schemas/Inner"}},
                        "inner": {
                            "anyOf": [
                                {"$ref": "#/components/schemas/Inner"},
                                {"type": "null"},
                            ]
                        },
                        "note": {"type": ["string", "null"]},
                        "raw": True,
                    },
                    "required": ["count", "flag", "items", "raw", "note"],
                },
                "SampleResult": {
                    "type": "object",
                    "properties": {"sample": {"$ref": "#/components/schemas/SamplePayload"}},
                    "required": ["sample"],
                },
            },
            methods=[
                {
                    "name": "sample.get",
                    "paramStructure": "by-name",
                    "params": [
                        {"name": "name", "required": True, "schema": {"type": "string"}},
                        {
                            "name": "limit",
                            "required": False,
                            "schema": {
                                "format": "uint",
                                "minimum": 0,
                                "type": ["integer", "null"],
                            },
                        },
                        {"name": "on", "required": False, "schema": {"type": ["string", "null"]}},
                    ],
                    "result": {
                        "name": "result",
                        "schema": {"$ref": "#/components/schemas/SampleResult"},
                    },
                }
            ],
        )

        source = render_fixture(module, document, ("sample.get",))
        self.assertEqual(source, render_fixture(module, document, ("sample.get",)))

        self.assertIn(
            "@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)",
            source,
        )
        self.assertIn("public data class SamplePayload(", source)
        self.assertIn("    public val count: ULong,", source)
        self.assertIn("    public val flag: Boolean,", source)
        self.assertIn("    public val items: List<Inner>,", source)
        self.assertIn("    public val note: String?,", source)
        self.assertIn("    public val raw: JsonElement,", source)
        self.assertIn(
            "    public val inner: OptionalNullable<Inner> = OptionalNullable.Omitted,",
            source,
        )
        self.assertIn("public object SampleGetRpc", source)
        self.assertIn("        name: String,", source)
        self.assertIn(
            "        limit: OptionalNullable<ULong> = OptionalNullable.Omitted,",
            source,
        )
        self.assertIn(
            "        on: OptionalNullable<String> = OptionalNullable.Omitted,",
            source,
        )
        self.assertIn('                put("name", JsonPrimitive(name))', source)
        self.assertIn(
            '                limit.writeTo("limit", this) { JsonPrimitive(it) }',
            source,
        )
        self.assertIn('        return decodeSampleResult(session.call("sample.get", params))', source)
        self.assertIn('value.requiredValue("items").requiredArray("items").map { decodeInner(it) }', source)
        self.assertIn("internal fun decodeSampleResult(element: JsonElement): SampleResult", source)
        self.assertIn('value.optionalNullable("inner") { decodeInner(it) }', source)
        self.assertIn(
            'value.requiredValue("note").let { if (it is JsonNull) null else it.requiredString("note") }',
            source,
        )

    def test_renders_outgoing_array_bounds_from_schema(self):
        module = load_generator_module()
        array = {"type": "array", "items": {"type": "string"}}
        bounds_by_name = {
            "bounded": {"minItems": 1, "maxItems": 3},
            "lower": {"minItems": 2},
            "upper": {"maxItems": 0},
            "unbounded": {},
        }
        document = descriptor_document(
            schemas={
                "SampleResult": {
                    "type": "object",
                    "properties": {"ok": {"type": "boolean"}},
                    "required": ["ok"],
                },
            },
            methods=[
                {
                    "name": "sample.send",
                    "paramStructure": "by-name",
                    "params": [
                        {"name": name, "required": True, "schema": array | bounds}
                        for name, bounds in bounds_by_name.items()
                    ],
                    "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
                }
            ],
        )

        wire, calls = module.generate_kotlin_bindings(document, ("sample.send",))
        helper = "fun <T> List<T>.checkedArraySize("
        self.assertIn(f"internal {helper}", wire)
        self.assertNotIn(helper, calls)
        self.assertNotIn("public object SampleSendRpc", wire)
        method = calls.split("public object SampleSendRpc", 1)[1].split("\n}", 1)[0]

        for name, bounds in (
            ("bounded", "1, 3"),
            ("lower", "2, 2147483647"),
            ("upper", "0, 0"),
        ):
            with self.subTest(name=name):
                self.assertIn(f'{name}.checkedArraySize("{name}", {bounds}).map {{ JsonPrimitive(it) }}', method)
        self.assertIn('put("unbounded", buildJsonArray { unbounded.forEach { add(JsonPrimitive(it)) } })', method)

    def test_renders_numeric_scalars_and_schemaless_values(self):
        module = load_generator_module()
        document = descriptor_document(
            schemas={
                "SampleResult": {
                    "type": "object",
                    "properties": {
                        "ratio": {"type": "number", "format": "double"},
                        "code": {"type": ["integer", "null"], "format": "int32"},
                        "cols": {"type": "integer", "format": "uint16", "minimum": 1, "maximum": 65535},
                        "progress": {
                            "type": ["integer", "null"],
                            "format": "uint8",
                            "minimum": 0,
                            "maximum": 255,
                        },
                        "payload": {},
                    },
                    "required": ["ratio", "code", "cols", "payload"],
                },
            },
            methods=[
                {
                    "name": "sample.get",
                    "paramStructure": "by-name",
                    "params": [
                        {
                            "name": "timeout",
                            "required": False,
                            "schema": {"type": ["number", "null"], "format": "double"},
                        }
                    ],
                    "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
                }
            ],
        )

        source = render_fixture(module, document, ("sample.get",))

        self.assertIn("    public val ratio: Double,", source)
        self.assertIn("    public val code: Int?,", source)
        self.assertIn("    public val cols: UShort,", source)
        self.assertIn("    public val progress: OptionalNullable<UByte> = OptionalNullable.Omitted,", source)
        self.assertIn("    public val payload: JsonElement,", source)
        self.assertIn("        timeout: OptionalNullable<Double> = OptionalNullable.Omitted,", source)
        self.assertIn('timeout.writeTo("timeout", this) { encodedDouble(it) }', source)
        self.assertIn('value.requiredValue("ratio").requiredDouble("ratio")', source)
        self.assertIn(
            'value.requiredValue("code").let { if (it is JsonNull) null else it.requiredInt("code") }',
            source,
        )
        self.assertIn('requiredUShort("cols")', source)
        self.assertIn('value.optionalNullable("progress") { it.requiredUByte("progress") }', source)
        self.assertIn('value.requiredValue("payload")', source)

    def test_accepts_nullable_oneOf_and_rejects_composite_oneOf(self):
        module = load_generator_module()
        nullable = descriptor_document(
            schemas={
                "Inner": {
                    "type": "object",
                    "properties": {"text": {"type": "string"}},
                    "required": ["text"],
                },
                "SampleResult": {
                    "type": "object",
                    "properties": {
                        "value": {
                            "oneOf": [
                                {"$ref": "#/components/schemas/Inner"},
                                {"type": "null"},
                            ]
                        }
                    },
                    "required": ["value"],
                },
            },
            methods=[
                {
                    "name": "sample.get",
                    "paramStructure": "by-name",
                    "params": [],
                    "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
                }
            ],
        )
        source = render_fixture(module, nullable, ("sample.get",))
        self.assertIn("    public val value: Inner?,", source)

        composite = descriptor_document(
            schemas={
                "Inner": {
                    "type": "object",
                    "properties": {"text": {"type": "string"}},
                    "required": ["text"],
                },
                "SampleResult": {
                    "type": "object",
                    "properties": {
                        "value": {
                            "oneOf": [
                                {"$ref": "#/components/schemas/Inner"},
                                {"type": "string"},
                            ]
                        }
                    },
                    "required": ["value"],
                },
            },
            methods=nullable["methods"],
        )
        with self.assertRaises(module.CodegenError) as raised:
            module.generate_kotlin_bindings(composite, ("sample.get",))
        self.assertIn("unsupported oneOf", str(raised.exception))

    def test_validates_integer_and_number_ranges(self):
        module = load_generator_module()

        def render(property_schema):
            document = descriptor_document(
                schemas={
                    "SampleResult": {
                        "type": "object",
                        "properties": {"field": property_schema},
                        "required": ["field"],
                    }
                },
                methods=[SAMPLE_METHOD],
            )
            return render_fixture(module, document, ("sample.get",))

        cases = {
            "uint16 above range": ({"type": "integer", "format": "uint16", "maximum": 65536}, "unsupported maximum"),
            "uint8 negative minimum": ({"type": "integer", "format": "uint8", "minimum": -1}, "unsupported minimum"),
            "int32 below range": (
                {"type": "integer", "format": "int32", "minimum": -2147483649},
                "unsupported minimum",
            ),
            "int32 above range": (
                {"type": "integer", "format": "int32", "maximum": 2147483648},
                "unsupported maximum",
            ),
            "minimum above maximum": (
                {"type": "integer", "format": "int32", "minimum": 5, "maximum": 1},
                "minimum exceeds maximum",
            ),
            "unsupported integer format": ({"type": "integer", "format": "int64"}, "unsupported integer format"),
            "unsupported number format": ({"type": "number", "format": "float"}, "unsupported number format"),
            "non-finite number bound": (
                {"type": "number", "format": "double", "maximum": 1e999},
                "unsupported maximum",
            ),
        }
        for label, (schema, expected) in cases.items():
            with self.subTest(label=label):
                with self.assertRaises(module.CodegenError) as raised:
                    render(schema)
                self.assertIn(expected, str(raised.exception))

        accepted = render({"type": "integer", "format": "int32", "minimum": -2147483648, "maximum": 2147483647})
        self.assertIn("    public val field: Int,", accepted)
        accepted_short = render({"type": "integer", "format": "uint16", "minimum": 1, "maximum": 65535})
        self.assertIn("    public val field: UShort,", accepted_short)

    def test_renders_optional_non_null_members_as_three_state_optional(self):
        module = load_generator_module()
        document = descriptor_document(
            schemas={
                "SampleResult": {
                    "type": "object",
                    "properties": {
                        "temporary": {"type": "boolean", "default": False},
                        "payload": {"type": "string", "default": ""},
                        "name": {"type": ["string", "null"], "default": None},
                    },
                },
            },
            methods=[
                {
                    "name": "sample.get",
                    "paramStructure": "by-name",
                    "params": [
                        {
                            "name": "all",
                            "required": False,
                            "schema": {"type": "boolean", "default": False},
                        },
                    ],
                    "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
                }
            ],
        )

        source = render_fixture(module, document, ("sample.get",))

        self.assertIn("public sealed interface Optional<out T>", source)
        self.assertIn("    public val temporary: Optional<Boolean> = Optional.Omitted,", source)
        self.assertIn("    public val payload: Optional<String> = Optional.Omitted,", source)
        self.assertIn(
            "    public val name: OptionalNullable<String> = OptionalNullable.Omitted,",
            source,
        )
        self.assertNotIn("= false", source)
        self.assertNotIn("= \'\'", source)
        self.assertIn("        all: Optional<Boolean> = Optional.Omitted,", source)
        self.assertIn(
            'value.optional("temporary") { it.requiredBoolean("temporary") }',
            source,
        )
        self.assertIn('value.optional("payload") { it.requiredString("payload") }', source)
        self.assertIn('value.optionalNullable("name") { it.requiredString("name") }', source)
        self.assertIn('all.writeTo("all", this) { JsonPrimitive(it) }', source)

    def test_optional_member_keeps_a_schema_default_out_of_the_kotlin_declaration(self):
        module = load_generator_module()
        document = descriptor_document(
            schemas={
                "Display": {
                    "type": "object",
                    "properties": {
                        "fg": {"type": ["string", "null"]},
                    },
                },
                "SampleResult": {
                    "type": "object",
                    "properties": {
                        "display": {
                            "$ref": "#/components/schemas/Display",
                            "default": {"fg": None},
                        }
                    },
                },
            },
            methods=[
                {
                    "name": "sample.get",
                    "paramStructure": "by-name",
                    "params": [],
                    "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
                }
            ],
        )

        source = render_fixture(module, document, ("sample.get",))

        self.assertIn("    public val display: Optional<Display> = Optional.Omitted,", source)
        self.assertNotIn('= Display(', source)

    def test_pinned_wait_result_preserves_recursive_children(self):
        module = load_generator_module()
        document = json.loads((ROOT / "codegen/rpc-contracts.json").read_text(encoding="utf-8"))

        source = render_fixture(module, document)

        self.assertEqual(source.count("public data class WaitResult("), 1)
        self.assertIn("    public val children: List<WaitResult>,", source)
        self.assertIn(
            'children = value.requiredValue("children").requiredArray("children").map { decodeWaitResult(it) },',
            source,
        )
        self.assertIn('return decodeWaitResult(session.call("terminal.wait", params))', source)

    def test_renders_enums_that_keep_unknown_values(self):
        module = load_generator_module()
        document = descriptor_document(
            schemas={
                "Children": {"type": "string", "enum": ["any", "all"]},
                "IdleOrWorking": {"type": "string", "enum": ["idle", "working"]},
                "SampleResult": {
                    "type": "object",
                    "properties": {
                        "children": {"$ref": "#/components/schemas/Children"},
                        "state": {
                            "anyOf": [
                                {"$ref": "#/components/schemas/IdleOrWorking"},
                                {"type": "null"},
                            ]
                        },
                    },
                    "required": ["children"],
                },
            },
            methods=[
                {
                    "name": "sample.get",
                    "paramStructure": "by-name",
                    "params": [
                        {
                            "name": "children",
                            "required": True,
                            "schema": {"$ref": "#/components/schemas/Children"},
                        }
                    ],
                    "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
                }
            ],
        )

        source = render_fixture(module, document, ("sample.get",))

        self.assertIn("public sealed interface Children {", source)
        self.assertIn("    public data object Any : Children", source)
        self.assertIn("    public data object All : Children", source)
        self.assertIn("    public data class Unknown(\n        public val value: String,\n    ) : Children", source)
        self.assertIn("public sealed interface IdleOrWorking {", source)
        self.assertIn("    public data object Idle : IdleOrWorking", source)
        self.assertIn("    public data object Working : IdleOrWorking", source)
        self.assertIn("    public val state: OptionalNullable<IdleOrWorking> = OptionalNullable.Omitted,", source)
        self.assertIn("private fun decodeChildren(element: JsonElement): Children {", source)
        self.assertIn('"any" -> Children.Any', source)
        self.assertIn("else -> Children.Unknown(word)", source)
        self.assertIn("internal fun encodeChildren(value: Children): JsonElement {", source)
        self.assertIn('-> "any"', source)
        self.assertIn('put("children", encodeChildren(children))', source)

    def test_renders_dictionaries_with_scalar_and_reference_values(self):
        module = load_generator_module()
        document = descriptor_document(
            schemas={
                "Status": {
                    "type": "object",
                    "properties": {"state": {"type": "string"}},
                    "required": ["state"],
                },
                "SampleResult": {
                    "type": "object",
                    "properties": {
                        "labels": {
                            "type": "object",
                            "additionalProperties": {"type": "string"},
                        },
                        "records": {
                            "anyOf": [
                                {
                                    "type": "object",
                                    "additionalProperties": {"$ref": "#/components/schemas/Status"},
                                },
                                {"type": "null"},
                            ]
                        },
                    },
                    "required": ["labels"],
                },
            },
            methods=[
                {
                    "name": "sample.get",
                    "paramStructure": "by-name",
                    "params": [
                        {
                            "name": "labels",
                            "required": True,
                            "schema": {
                                "type": "object",
                                "additionalProperties": {"type": "string"},
                            },
                        }
                    ],
                    "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
                }
            ],
        )

        source = render_fixture(module, document, ("sample.get",))

        self.assertIn("    public val labels: Map<String, String>,", source)
        self.assertIn(
            "    public val records: OptionalNullable<Map<String, Status>> = OptionalNullable.Omitted,",
            source,
        )
        self.assertIn(
            'value.requiredValue("labels").requiredMap("labels") { item -> item.requiredString("labels") }',
            source,
        )
        self.assertIn(
            'value.optionalNullable("records") { it.requiredMap("records") { item -> decodeStatus(item) } },',
            source,
        )
        self.assertIn('put("labels",', source)
        self.assertIn("labels.forEach { (key, item) -> put(key, JsonPrimitive(item)) }", source)

    def test_renders_non_scalar_parameters_and_encodes_referenced_models(self):
        module = load_generator_module()
        document = descriptor_document(
            schemas={
                "Display": {
                    "type": "object",
                    "properties": {
                        "fg": {"type": ["string", "null"]},
                        "cell": {"anyOf": [{"type": "array", "items": {"type": "integer", "format": "uint32"}}, {"type": "null"}]},
                    },
                },
                "Edit": {
                    "type": "object",
                    "properties": {"old": {"type": "string"}, "new": {"type": "string"}},
                    "required": ["old", "new"],
                },
                "ResultOnly": {
                    "type": "object",
                    "properties": {"text": {"type": "string"}},
                    "required": ["text"],
                },
                "SampleResult": {
                    "type": "object",
                    "properties": {"only": {"$ref": "#/components/schemas/ResultOnly"}},
                    "required": ["only"],
                },
            },
            methods=[
                {
                    "name": "sample.edit",
                    "paramStructure": "by-name",
                    "params": [
                        {
                            "name": "edits",
                            "required": True,
                            "schema": {
                                "type": "array",
                                "items": {"$ref": "#/components/schemas/Edit"},
                            },
                        },
                        {
                            "name": "argv",
                            "required": False,
                            "schema": {"type": "array", "items": {"type": "string"}},
                        },
                        {
                            "name": "display",
                            "required": False,
                            "schema": {"$ref": "#/components/schemas/Display"},
                        },
                        {"name": "payload", "required": True, "schema": {}},
                        {
                            "name": "fallback",
                            "required": True,
                            "schema": {
                                "anyOf": [
                                    {"$ref": "#/components/schemas/Display"},
                                    {"type": "null"},
                                ]
                            },
                        },
                    ],
                    "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
                }
            ],
        )

        source = render_fixture(module, document, ("sample.edit",))

        self.assertIn("        edits: List<Edit>,", source)
        self.assertIn("        argv: Optional<List<String>> = Optional.Omitted,", source)
        self.assertIn("        display: Optional<Display> = Optional.Omitted,", source)
        self.assertIn("        payload: JsonElement,", source)
        self.assertIn("        fallback: Display?,", source)
        self.assertIn("internal fun encodeEdit(", source)
        self.assertIn('put("old", JsonPrimitive(value.old))', source)
        self.assertIn("internal fun encodeDisplay(", source)
        self.assertIn('value.fg.writeTo("fg", this) { JsonPrimitive(it) }', source)
        self.assertIn("value.additionalProperties.forEach { (key, item) -> put(key, item) }", source)
        self.assertIn("buildJsonArray { edits.forEach { add(encodeEdit(it)) } }", source)
        self.assertIn(
            'argv.writeTo("argv", this) { buildJsonArray { it.forEach { add(JsonPrimitive(it)) } } }',
            source,
        )
        self.assertIn('put("payload", payload)', source)
        self.assertIn('put("fallback", fallback?.let { encodeDisplay(it) } ?: JsonNull)', source)
        self.assertNotIn("encodeResultOnly(", source)
        self.assertIn("private fun decodeResultOnly(", source)
        self.assertIn("internal fun decodeSampleResult(", source)

    def test_renders_inline_objects_with_derived_names(self):
        module = load_generator_module()
        document = descriptor_document(
            schemas={
                "SampleResult": {
                    "type": "object",
                    "properties": {
                        "size": {
                            "type": "object",
                            "properties": {
                                "cols": {"type": "integer", "format": "uint16"},
                                "rows": {"type": "integer", "format": "uint16"},
                            },
                            "required": ["cols", "rows"],
                        }
                    },
                    "required": ["size"],
                },
            },
            methods=[
                {
                    "name": "sample.get",
                    "paramStructure": "by-name",
                    "params": [
                        {
                            "name": "options",
                            "required": False,
                            "schema": {
                                "type": "object",
                                "properties": {"name": {"type": "string"}},
                                "required": ["name"],
                            },
                        }
                    ],
                    "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
                }
            ],
        )

        source = render_fixture(module, document, ("sample.get",))

        self.assertIn("public data class SampleResultSize(", source)
        self.assertIn("public data class SampleGetOptions(", source)
        self.assertIn("        options: Optional<SampleGetOptions> = Optional.Omitted,", source)
        self.assertIn('private fun decodeSampleResultSize(element: JsonElement): SampleResultSize', source)
        self.assertIn("internal fun encodeSampleGetOptions(", source)

        collision = descriptor_document(
            schemas={
                "SampleResultSize": {"type": "object", "properties": {}},
                "SampleResult": {
                    "type": "object",
                    "properties": {
                        "size": {
                            "type": "object",
                            "properties": {"cols": {"type": "string"}},
                        }
                    },
                    "required": ["size"],
                },
            },
            methods=document["methods"],
        )
        with self.assertRaises(module.CodegenError) as raised:
            module.generate_kotlin_bindings(collision, ("sample.get",))
        self.assertIn("inline schema name 'SampleResultSize' collides", str(raised.exception))

    def test_binds_an_external_result_reference_only_through_the_auxiliary_definition(self):
        module = load_generator_module()
        discover = {
            "name": "rpc.discover",
            "paramStructure": "by-name",
            "params": [],
            "result": {"schema": {"$ref": "https://meta.open-rpc.org/"}},
        }
        source = render_fixture(module, descriptor_document({}, [discover]), ("rpc.discover",))
        self.assertIn("public object RpcDiscoverRpc", source)
        self.assertIn("public suspend fun discover(session: HerdrSession): JsonElement", source)

        other = {
            "name": "sample.get",
            "paramStructure": "by-name",
            "params": [],
            "result": {"schema": {"$ref": "https://example.invalid/schema"}},
        }
        with self.assertRaises(module.CodegenError) as raised:
            module.generate_kotlin_bindings(descriptor_document({}, [other]), ("sample.get",))
        self.assertIn("unsupported schema reference", str(raised.exception))

    def test_rejects_schema_constructs_outside_the_descriptor_vocabulary(self):
        module = load_generator_module()

        def sample(schemas, methods=None, bound=("sample.get",)):
            return render_fixture(module,
                descriptor_document(schemas, methods or [SAMPLE_METHOD]),
                bound,
            )

        base_inner = {"Inner": {"type": "object", "properties": {"text": {"type": "string"}}}}
        cases = {
            "type-less format": (
                {
                    **base_inner,
                    "SampleResult": {
                        "type": "object",
                        "properties": {"field": {"format": "uint32"}},
                        "required": ["field"],
                    },
                },
                "unsupported schema keyword 'format'",
            ),
            "type-less array items": (
                {
                    **base_inner,
                    "SampleResult": {
                        "type": "object",
                        "properties": {"field": {"items": {"type": "string"}}},
                        "required": ["field"],
                    },
                },
                "unsupported schema keyword 'items'",
            ),
            "type-less minimum": (
                {
                    **base_inner,
                    "SampleResult": {
                        "type": "object",
                        "properties": {"field": {"minimum": 5}},
                        "required": ["field"],
                    },
                },
                "unsupported schema keyword 'minimum'",
            ),
            "dictionary property without additionalProperties": (
                {
                    **base_inner,
                    "SampleResult": {
                        "type": "object",
                        "properties": {"labels": {"type": "object"}},
                        "required": ["labels"],
                    },
                },
                "unsupported object schema",
            ),
            "required property absent": (
                {
                    **base_inner,
                    "SampleResult": {"type": "object", "properties": {}, "required": ["gone"]},
                },
                "required property 'gone' is absent",
            ),
            "reserved model property": (
                {
                    **base_inner,
                    "SampleResult": {
                        "type": "object",
                        "properties": {"additionalProperties": {"type": "string"}},
                        "required": ["additionalProperties"],
                    },
                },
                "collides with generated additionalProperties",
            ),
            "kotlin name collision": (
                {
                    **base_inner,
                    "SampleResult": {
                        "type": "object",
                        "properties": {"a_b": {"type": "string"}, "aB": {"type": "string"}},
                        "required": ["a_b", "aB"],
                    },
                },
                "Kotlin property name 'aB' collides",
            ),
        }
        for label, (schemas, expected) in cases.items():
            with self.subTest(label=label):
                with self.assertRaises(module.CodegenError) as raised:
                    sample(schemas)
                self.assertIn(expected, str(raised.exception))

    def test_rejects_methods_outside_the_descriptor_vocabulary(self):
        module = load_generator_module()
        schemas = {
            "Inner": {"type": "object", "properties": {"text": {"type": "string"}}},
            "SampleResult": {"type": "object", "properties": {}},
        }

        def render(method, bound=("sample.get",)):
            return render_fixture(module,
                descriptor_document(schemas, [method]), bound
            )

        for reserved in ("session", "params"):
            reserved_param = {
                "name": "sample.get",
                "paramStructure": "by-name",
                "params": [
                    {
                        "name": reserved,
                        "required": True,
                        "schema": {"type": "string"},
                    }
                ],
                "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
            }
            with self.subTest(reserved=reserved):
                with self.assertRaises(module.CodegenError) as reserved_error:
                    render(reserved_param)
                self.assertIn(
                    f"collides with the generated parameter or local '{reserved}'",
                    str(reserved_error.exception),
                )

        by_position = {
            "name": "sample.get",
            "paramStructure": "by-position",
            "params": [],
            "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
        }
        with self.assertRaises(module.CodegenError) as structure_error:
            render(by_position)
        self.assertIn("unsupported sample.get parameter structure", str(structure_error.exception))

    def test_bound_method_must_exist_in_the_schema(self):
        module = load_generator_module()
        document = descriptor_document({}, [])

        with self.assertRaises(module.CodegenError) as missing:
            module.generate_kotlin_bindings(document, ("missing.method",))
        self.assertIn("bound RPC method 'missing.method' is not in the schema", str(missing.exception))

        unbound_method = {
            "name": "sample.get",
            "paramStructure": "by-name",
            "params": [],
            "result": {"schema": {"$ref": "#/components/schemas/Gone"}},
        }
        with self.assertRaises(module.CodegenError) as no_model:
            module.generate_kotlin_bindings(
                descriptor_document({}, [unbound_method]), ("sample.get",)
            )
        self.assertIn("missing component schema 'Gone'", str(no_model.exception))

    def test_pinned_schema_manifest_matches_independently_extracted_contracts(self):
        pinned_schema = json.loads(
            (ROOT / "schema" / "hc.openrpc.json").read_text(encoding="utf-8")
        )
        with tempfile.TemporaryDirectory() as directory:
            output_path = Path(directory) / "contracts.json"
            result = self.run_generator(
                ROOT / "schema" / "hc.openrpc.json",
                ROOT / "upstream.lock",
                output_path,
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            manifest = json.loads(output_path.read_text(encoding="utf-8"))

        self.assertEqual(manifest["schema_sha256"], SCHEMA_SHA256)
        self.assertEqual(manifest["openrpc"], pinned_schema["openrpc"])
        self.assertTrue(json_values_equal(manifest["info"], pinned_schema["info"]))
        self.assertTrue(
            json_values_equal(manifest["components"], pinned_schema["components"])
        )
        self.assertTrue(json_values_equal(manifest["methods"], pinned_schema["methods"]))
        self.assertEqual(manifest["openrpc"], "1.3.2")
        self.assertEqual(manifest["info"]["version"], "0.1.23")
        self.assertEqual(
            manifest["components"]["schemas"]["Display"]["properties"].keys(),
            {"bg", "cell", "cursor", "fg"},
        )
        self.assertEqual(
            [method["name"] for method in manifest["methods"]],
            [
                "hello",
                "server.status",
                "server.stop",
                "server.restart",
                "terminal.run",
                "templates.list",
                "terminal.list",
                "terminal.get",
                "terminal.kill",
                "terminal.rm",
                "terminal.keep",
                "terminal.label",
                "terminal.read",
                "terminal.attach",
                "terminal.send",
                "terminal.wait",
                "terminal.keys",
                "terminal.interrupt",
                "terminal.put",
                "terminal.put_begin",
                "terminal.put_chunk",
                "terminal.put_finish",
                "terminal.put_abort",
                "machine.exec",
                "file.read",
                "file.write",
                "file.edit",
                "doc.get",
                "doc.set",
                "events.subscribe",
                "machine.add",
                "machine.list",
                "machine.connect",
                "machine.rename",
                "machine.rm",
                "rpc.discover",
            ],
        )
        methods = {method["name"]: method for method in manifest["methods"]}
        get_params = methods["terminal.get"]["params"]
        self.assertEqual([param["name"] for param in get_params], ["caller", "terminal"])
        self.assertEqual([param.get("required", False) for param in get_params], [False, True])
        self.assertEqual(
            [param["schema"]["type"] for param in get_params],
            [["string", "null"], "string"],
        )
        self.assertEqual(
            methods["terminal.get"]["result"]["schema"],
            {"$ref": "#/components/schemas/Terminal"},
        )
        attach_display_schema = methods["terminal.attach"]["params"][2]["schema"]
        self.assertEqual(attach_display_schema["$ref"], "#/components/schemas/Display")
        self.assertEqual(
            attach_display_schema["default"],
            {"bg": None, "cell": None, "cursor": None, "fg": None},
        )

    def test_every_pinned_method_is_bound_or_unbound_with_a_stated_reason(self):
        module = load_generator_module()
        pinned = json.loads(
            (ROOT / "schema" / "hc.openrpc.json").read_text(encoding="utf-8")
        )
        names = {method["name"] for method in pinned["methods"]}
        bound = set(module.BOUND_METHODS)
        unbound = set(module.UNBOUND_METHODS)
        self.assertEqual(len(names), 36)
        self.assertEqual(bound & unbound, set(), "a method cannot be both bound and unbound")
        self.assertEqual(bound | unbound, names, "every pinned method needs one outcome")
        self.assertIn("hello", bound, "hello keeps a typed result accessor")
        for method, reason in module.UNBOUND_METHODS.items():
            self.assertIn(method, names)
            self.assertTrue(reason.strip(), f"{method} needs a stated refusal reason")

    def test_complete_coverage_check_rejects_a_method_without_an_outcome(self):
        module = load_generator_module()
        document = descriptor_document(
            schemas={"SampleResult": {"type": "object", "properties": {}}},
            methods=[
                {"name": method, "params": [], "result": {"schema": {}}}
                for method in sorted(module.BOUND_METHODS)
            ]
            + [
                {
                    "name": "sample.unbound",
                    "params": [],
                    "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
                }
            ],
        )
        with self.assertRaises(module.CodegenError) as error:
            module.assert_complete_coverage(document)
        self.assertIn("no typed outcome", str(error.exception))
        self.assertIn("sample.unbound", str(error.exception))

    def test_session_result_rendering_is_defined_only_for_hello(self):
        module = load_generator_module()
        module.SESSION_RESULT_METHODS = frozenset({"sample.get"})
        document = descriptor_document(
            schemas={"SampleResult": {"type": "object", "properties": {}}},
            methods=[
                {
                    "name": "sample.get",
                    "paramStructure": "by-name",
                    "params": [],
                    "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
                }
            ],
        )
        with self.assertRaises(module.CodegenError) as error:
            module.generate_kotlin_bindings(document, ("sample.get",))
        self.assertIn("defined only for hello", str(error.exception))

    def test_raw_call_refusals_cover_every_unbound_method_and_name_their_reason(self):
        module = load_generator_module()
        pinned = json.loads(
            (ROOT / "schema" / "hc.openrpc.json").read_text(encoding="utf-8")
        )
        names = {method["name"] for method in pinned["methods"]}
        refused = module.REFUSED_RAW_CALLS
        self.assertTrue(set(module.UNBOUND_METHODS) <= set(refused))
        self.assertEqual(
            set(refused) - set(module.BOUND_METHODS) - set(module.SESSION_RESULT_METHODS),
            set(module.UNBOUND_METHODS),
        )
        self.assertIn("hello", refused)
        for method, reason in refused.items():
            self.assertIn(method, names)
            self.assertTrue(reason.strip(), f"{method} needs a stated refusal reason")

    def test_generated_output_refuses_raw_calls_with_the_stated_reasons(self):
        module = load_generator_module()
        with tempfile.TemporaryDirectory() as directory:
            output_path = Path(directory) / "contracts.json"
            kotlin_path = Path(directory) / "TemplatesRpc.kt"
            result = self.run_generator(
                ROOT / "schema" / "hc.openrpc.json",
                ROOT / "upstream.lock",
                output_path,
                kotlin_output=kotlin_path,
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            generated = kotlin_path.read_text(encoding="utf-8")
        self.assertIn("public object UnsupportedRpcMethods", generated)
        for method, reason in module.REFUSED_RAW_CALLS.items():
            self.assertIn(f'"{method}" to ', generated)
            self.assertIn(reason, generated)
        for method in module.UNBOUND_METHODS:
            object_name = "".join(part.title() for part in method.split(".")) + "Rpc"
            self.assertNotIn(f"public object {object_name}", generated)

    def test_hello_binding_reads_the_negotiated_result_without_calling_hello(self):
        module = load_generator_module()
        document = descriptor_document(
            schemas={
                "HelloResult": {
                    "type": "object",
                    "properties": {"version": {"type": "string"}},
                    "required": ["version"],
                }
            },
            methods=[
                {
                    "name": "hello",
                    "paramStructure": "by-name",
                    "params": [
                        {
                            "name": "framed",
                            "required": False,
                            "schema": {"type": "boolean"},
                        }
                    ],
                    "result": {"schema": {"$ref": "#/components/schemas/HelloResult"}},
                }
            ],
        )
        source = render_fixture(module, document, ("hello",))
        self.assertIn("public object HelloRpc", source)
        self.assertIn("public fun decode(element: JsonElement): HelloResult", source)
        self.assertIn("public fun result(session: HerdrSession): HelloResult = decode(session.hello)", source)
        self.assertIn("decodeHelloResult(element)", source)
        self.assertNotIn('session.call("hello"', source)
        self.assertIn("public suspend fun connect(", source.split("public object HelloRpc")[1])
        self.assertIn("framed: Optional<Boolean> = Optional.Omitted", source.split("public object HelloRpc")[1])

    def test_parameter_name_overrides_keep_the_pinned_wire_name(self):
        module = load_generator_module()
        pinned = json.loads(
            (ROOT / "schema" / "hc.openrpc.json").read_text(encoding="utf-8")
        )
        methods = {method["name"]: method for method in pinned["methods"]}
        for (method, wire_name), kotlin_name in module.PARAM_KOTLIN_NAMES.items():
            self.assertIn(method, methods)
            param_names = [param["name"] for param in methods[method]["params"]]
            self.assertIn(wire_name, param_names)
            self.assertNotIn(kotlin_name, param_names)
        with tempfile.TemporaryDirectory() as directory:
            output_path = Path(directory) / "contracts.json"
            kotlin_path = Path(directory) / "TemplatesRpc.kt"
            result = self.run_generator(
                ROOT / "schema" / "hc.openrpc.json",
                ROOT / "upstream.lock",
                output_path,
                kotlin_output=kotlin_path,
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            generated = kotlin_path.with_name("RpcCalls.kt").read_text(encoding="utf-8")
        self.assertIn('sessionName.writeTo("session", this)', generated)

    def test_stream_open_keeps_checked_session_separate_from_call_session(self):
        module = load_generator_module()
        nullable_string = {"type": ["string", "null"]}
        method = {
            "name": "stream.open",
            "paramStructure": "by-name",
            "params": [{"name": "session", "required": False, "schema": nullable_string}],
            "result": {"schema": {"$ref": "#/components/schemas/StreamReady"}},
        }
        schemas = {
            "StreamReady": {
                "type": "object",
                "properties": {"ready": {"type": "boolean"}, "session": nullable_string},
                "required": ["ready"],
            },
        }

        source = render_fixture(module,
            descriptor_document(schemas, [method]), ("stream.open",)
        )

        self.assertIn(
            "    public suspend fun open(\n"
            "        session: HerdrSession,\n"
            "        checkedSession: OptionalNullable<String> = OptionalNullable.Omitted,\n"
            "    ): StreamReady {",
            source,
        )
        self.assertIn('checkedSession.writeTo("session", this)', source)

    def test_method_descriptions_render_as_binding_kdoc(self):
        module = load_generator_module()
        document = descriptor_document(
            schemas={"SampleResult": {"type": "object", "properties": {}}},
            methods=[
                {
                    "name": "sample.get",
                    "description": "Changes the machine before it answers.",
                    "paramStructure": "by-name",
                    "params": [],
                    "result": {"schema": {"$ref": "#/components/schemas/SampleResult"}},
                }
            ],
        )
        source = render_fixture(module, document, ("sample.get",))
        self.assertIn("/** Changes the machine before it answers. */", source)

    def test_pinned_descriptions_reach_every_binding_that_has_one(self):
        module = load_generator_module()
        pinned = json.loads(
            (ROOT / "schema" / "hc.openrpc.json").read_text(encoding="utf-8")
        )
        methods = {method["name"]: method for method in pinned["methods"]}
        with tempfile.TemporaryDirectory() as directory:
            output_path = Path(directory) / "contracts.json"
            kotlin_path = Path(directory) / "TemplatesRpc.kt"
            result = self.run_generator(
                ROOT / "schema" / "hc.openrpc.json",
                ROOT / "upstream.lock",
                output_path,
                kotlin_output=kotlin_path,
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            generated = kotlin_path.with_name("RpcCalls.kt").read_text(encoding="utf-8")
        documented = 0
        for name in module.BOUND_METHODS:
            description = " ".join(methods[name].get("description", "").split())
            if not description:
                continue
            documented += 1
            self.assertIn(description[:40], generated, name)
        self.assertGreater(documented, 20)

    def run_with_schema_bytes(self, schema_bytes):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        schema_path = Path(directory.name) / "schema.json"
        lock_path = Path(directory.name) / "upstream.lock"
        output_path = Path(directory.name) / "contracts.json"
        schema_path.write_bytes(schema_bytes)
        digest = hashlib.sha256(schema_bytes).hexdigest()
        lock_path.write_text(f"core:\n  schema:\n    sha256: {digest}\n", encoding="utf-8")
        return self.run_generator(schema_path, lock_path, output_path)

    def run_with_documents(self, schema, lock_text=None):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        schema_path = Path(directory.name) / "schema.json"
        lock_path = Path(directory.name) / "upstream.lock"
        output_path = Path(directory.name) / "contracts.json"
        schema_path.write_text(json.dumps(schema), encoding="utf-8")
        digest = hashlib.sha256(schema_path.read_bytes()).hexdigest()
        lock_path.write_text(
            lock_text if lock_text is not None else f"core:\n  schema:\n    sha256: {digest}\n",
            encoding="utf-8",
        )
        return self.run_generator(schema_path, lock_path, output_path)

    def run_generator(self, schema_path, lock_path, output_path, check=False, kotlin_output=None):
        return subprocess.run(
            [
                sys.executable,
                str(GENERATOR),
                "--schema",
                str(schema_path),
                "--lock",
                str(lock_path),
                "--output",
                str(output_path),
                *(["--kotlin-output", str(kotlin_output)] if kotlin_output else []),
                *( ["--check"] if check else [] ),
            ],
            text=True,
            capture_output=True,
            check=False,
        )


if __name__ == "__main__":
    unittest.main()
