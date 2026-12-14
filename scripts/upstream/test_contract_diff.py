import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("contract_diff.py")


class ContractDiffTest(unittest.TestCase):
    def run_diff(self, old, new, old_wire="frames\n", new_wire="frames\n"):
        with tempfile.TemporaryDirectory() as tmp:
            paths = [Path(tmp) / name for name in ("old.json", "new.json", "old.md", "new.md")]
            for path, value in zip(paths, (old, new, old_wire, new_wire)):
                data = value if isinstance(value, str) else json.dumps(value)
                path.write_bytes(data.encode("utf-8"))
            return subprocess.run([sys.executable, str(SCRIPT), *map(str, paths)], text=True, capture_output=True)

    def test_reordering_keys_and_methods_is_not_a_change(self):
        old = {"methods": [{"name": "a", "params": [1, 2]}, {"name": "b"}], "components": {"schemas": {"X": {"type": "string"}}}}
        new = {"components": {"schemas": {"X": {"type": "string"}}}, "methods": [{"name": "b"}, {"params": [1, 2], "name": "a"}]}
        result = self.run_diff(old, new)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("No differences", result.stdout)

    def test_reports_methods_components_and_wire_independently(self):
        old = {"methods": [{"name": "removed"}, {"name": "changed", "params": [1, 2]}], "components": {"schemas": {"Model": {"type": "string"}}}}
        new = {"methods": [{"name": "added"}, {"name": "changed", "params": [2, 1]}], "components": {"schemas": {"Model": {"type": "number"}}}}
        result = self.run_diff(old, new, "old frame\n", "new frame\n")
        self.assertEqual(result.returncode, 1, result.stderr)
        for expected in ("added", "removed", "changed", "Model", '"string"', '"number"', "-old frame", "+new frame"):
            self.assertIn(expected, result.stdout)

    def test_wire_only_change_exits_one(self):
        schema = {"methods": [{"name": "hello"}]}
        result = self.run_diff(schema, schema, "old frame\n", "new frame\n")
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("Wire document changed:", result.stdout)
        self.assertIn("-old frame\n+new frame", result.stdout)

    def test_wire_final_newline_change_identifies_the_unterminated_line(self):
        schema = {"methods": []}
        result = self.run_diff(schema, schema, "frames\n", "frames")
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("-frames\n+frames\n\\ No newline at end of file\n", result.stdout)

    def test_wire_crlf_and_lf_are_equivalent(self):
        schema = {"methods": []}
        result = self.run_diff(schema, schema, "first\r\nlast\r\n", "first\nlast\n")
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_referenced_model_change_is_reported_with_identical_method(self):
        method = {"name": "get", "result": {"schema": {"$ref": "#/components/schemas/Model"}}}
        old = {"methods": [method], "components": {"schemas": {"Model": {"type": "string"}}}}
        new = {"methods": [method], "components": {"schemas": {"Model": {"type": "integer"}}}}
        result = self.run_diff(old, new)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("Model", result.stdout)

    def test_other_document_changes_are_not_silent(self):
        result = self.run_diff({"methods": [], "info": {"version": "1"}}, {"methods": [], "info": {"version": "2"}})
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("version", result.stdout)

    def test_duplicate_json_keys_are_bad_input(self):
        for bad, key in (
            ('{"methods":[{"name":"hello","name":"server.stop"}]}', "name"),
            ('{"methods":[],"methods":[{"name":"hello"}]}', "methods"),
            ('{"methods":[{"name":"hello","result":{"schema":{"type":"string","type":"number"}}}]}', "type"),
        ):
            with self.subTest(key=key):
                result = self.run_diff({"methods": [{"name": "hello"}]}, bad)
                self.assertEqual(result.returncode, 2, result.stdout)
                self.assertEqual(result.stdout, "")
                self.assertIn("new.json:", result.stderr)
                self.assertIn("duplicate JSON key", result.stderr)
                self.assertIn(repr(key), result.stderr)

    def test_non_json_constants_are_bad_input(self):
        for token in ("NaN", "Infinity", "-Infinity"):
            with self.subTest(token=token):
                bad = '{"methods":[{"name":"hello","default":' + token + '}]}'
                result = self.run_diff({"methods": [{"name": "hello"}]}, bad)
                self.assertEqual(result.returncode, 2, result.stdout)
                self.assertEqual(result.stdout, "")
                self.assertIn("new.json:", result.stderr)
                self.assertIn("invalid JSON constant", result.stderr)
                self.assertIn(repr(token), result.stderr)

    def test_decimal_constraints_that_lose_precision_are_bad_input(self):
        schema = '{"methods":[{"name":"hello","result":{"schema":{"maximum":%s}}}]}'
        for old, new, path, token in (
            ("9007199254740992.0", "9007199254740993.0", "new.json", "9007199254740993.0"),
            ("1e400", "2e400", "old.json", "1e400"),
            ("0.0", "2e400", "new.json", "2e400"),
            ("0.0", "1e-400", "new.json", "1e-400"),
        ):
            with self.subTest(old=old, new=new):
                result = self.run_diff(schema % old, schema % new)
                self.assertEqual(result.returncode, 2, result.stdout)
                self.assertEqual(result.stdout, "")
                self.assertIn(f"{path}:", result.stderr)
                self.assertIn(f"JSON number {token!r} cannot round-trip", result.stderr)

    def test_round_trippable_decimal_constraints_are_compared(self):
        schema = '{"methods":[{"name":"hello","result":{"schema":{"maximum":%s}}}]}'
        same = self.run_diff(schema % "0.1", schema % "1e-1")
        self.assertEqual(same.returncode, 0, same.stderr)
        changed = self.run_diff(schema % "0.1", schema % "0.2")
        self.assertEqual(changed.returncode, 1, changed.stderr)
        self.assertIn('"maximum": 0.1', changed.stdout)
        self.assertIn('"maximum": 0.2', changed.stdout)

    def test_diff_escapes_lone_surrogates_in_schema_strings(self):
        old = {"methods": [{"name": "hello", "description": "before"}]}
        new = {"methods": [{"name": "hello", "description": "\ud800"}]}
        result = self.run_diff(old, new)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertEqual(result.stderr, "")
        self.assertIn('-  "description": "before"', result.stdout)
        self.assertIn('+  "description": "\\ud800"', result.stdout)

    def test_diff_escapes_lone_surrogates_in_schema_headings(self):
        old = {"methods": []}
        new = {"methods": [{"name": "\ud800"}], "\udfff": "new section"}
        result = self.run_diff(old, new)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertEqual(result.stderr, "")
        self.assertRegex(result.stdout, r"Method added:[^\n]*\\ud800")
        self.assertRegex(result.stdout, r"OpenRPC section changed:[^\n]*\\udfff")

    def test_bad_input_is_distinct(self):
        for bad in ('{', {}, {"methods": {}}, {"methods": [{}]}, {"methods": [{"name": ""}]}, {"methods": [{"name": "a"}, {"name": "a"}]}):
            with self.subTest(bad=bad):
                result = self.run_diff(bad, {"methods": []})
                self.assertEqual(result.returncode, 2, result.stderr)
                self.assertIn("error", result.stderr.lower())


if __name__ == "__main__":
    unittest.main()
