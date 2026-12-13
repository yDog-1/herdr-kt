import hashlib
import json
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


class RpcCodegenTest(unittest.TestCase):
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
            "generator_version": "0.3.0",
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
            generated = kotlin_path.read_bytes()
            self.assertIn(b"public object TemplatesRpc", generated)
            self.assertIn(b"public object ServerStatusRpc", generated)
            self.assertIn(b"public data class StatusResult", generated)
            self.assertIn(b"public sealed interface OptionalNullable", generated)
            self.assertIn(b"public suspend fun status", generated)
            self.assertIn(b"public suspend fun list", generated)
            self.assertIn(b"session.call(\"templates.list\")", generated)
            self.assertIn(b"additionalProperties", generated)
            second = self.run_generator(*args, kotlin_output=kotlin_path)
            self.assertEqual(second.returncode, 0, second.stderr)
            self.assertEqual(kotlin_path.read_bytes(), generated)

            kotlin_path.write_text("stale\n", encoding="utf-8")
            stale = self.run_generator(*args, kotlin_output=kotlin_path, check=True)
            self.assertNotEqual(stale.returncode, 0)
            self.assertIn("generated Kotlin bindings are stale", stale.stderr)

    def test_typed_binding_generator_rejects_unsupported_model_shapes(self):
        with tempfile.TemporaryDirectory() as directory:
            output_path = Path(directory) / "contracts.json"
            kotlin_path = Path(directory) / "TemplatesRpc.kt"
            schema_path = ROOT / "schema" / "hc.openrpc.json"
            lock_path = ROOT / "upstream.lock"
            changed_schema = Path(directory) / "schema.json"
            lock = Path(directory) / "upstream.lock"
            cases = (
                ("property type change", lambda schema: schema["components"]["schemas"]["TemplateInfo"]["properties"]["name"].update(type="integer")),
                ("additionalProperties keyword", lambda schema: schema["components"]["schemas"]["TemplateInfo"].update(additionalProperties=False)),
                ("status requiredness drift", lambda schema: schema["components"]["schemas"]["StatusResult"]["required"].remove("pid")),
                ("status nested type drift", lambda schema: schema["components"]["schemas"]["HolderInfo"]["properties"]["pid"].update(format="uint64")),
                ("status additional field", lambda schema: schema["components"]["schemas"]["StatusResult"]["properties"].update(future={"type": "string"})),
                ("status boolean number mismatch", lambda schema: schema["components"]["schemas"]["StatusResult"]["properties"]["uptime_ms"].update(minimum=False)),
                ("status parameter structure", lambda schema: next(method for method in schema["methods"] if method["name"] == "server.status").update(paramStructure="by-position")),
            )

            for expected_error, change in cases:
                with self.subTest(expected_error=expected_error):
                    schema = json.loads(schema_path.read_text(encoding="utf-8"))
                    change(schema)
                    changed_schema.write_text(json.dumps(schema), encoding="utf-8")
                    digest = hashlib.sha256(changed_schema.read_bytes()).hexdigest()
                    lock.write_text(f"core:\n  schema:\n    sha256: {digest}\n", encoding="utf-8")

                    result = self.run_generator(changed_schema, lock, output_path, kotlin_output=kotlin_path)
                    self.assertNotEqual(result.returncode, 0)
                    if expected_error == "status parameter structure":
                        self.assertIn("unsupported server.status parameter structure", result.stderr)
                    else:
                        shape = (
                            "HolderInfo"
                            if expected_error == "status nested type drift"
                            else "StatusResult"
                            if expected_error.startswith("status ")
                            else "TemplateInfo"
                        )
                        self.assertIn(f"unsupported {shape} schema shape", result.stderr)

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
