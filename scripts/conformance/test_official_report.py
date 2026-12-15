import csv
import hashlib
import io
import json
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch
from pathlib import Path

import official_report


class OfficialReportTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.inventory = self.root / "inventory.tsv"
        self.mapping = self.root / "mapping.json"
        self.results = self.root / "results"
        self.results.mkdir()
        self.row = dict(source="Core", test_id="Core:src/a.rs::foo", file="src/a.rs", function="foo", file_sha256="a" * 64, **{"class": "B"}, exclusion_or_action_reason="audited assertion", cfg="test", ignored="not ignored", upstream_result="not run", kotlin_test_id="not yet implemented")
        self.write_inventory([self.row])
        self.entry = {"test_id": self.row["test_id"], "file_sha256": "a" * 64, "scope": "full", "assertions": [{"assertion": "returns bytes", "tests": [{"class": "sdk.Test", "test": "reads"}]}], "exclusions": []}
        self.write_mapping([self.entry])
        self.xml()

    def write_inventory(self, rows):
        with self.inventory.open("w", newline="") as stream:
            writer = csv.DictWriter(stream, fieldnames=list(self.row), delimiter="\t", lineterminator="\n")
            writer.writeheader()
            writer.writerows(rows)
        self.digest = hashlib.sha256(self.inventory.read_bytes()).hexdigest()

    def write_mapping(self, entries):
        self.mapping.write_text(json.dumps({"version": 1, "entries": entries}))

    def xml(self, outcome="", name="reads"):
        tag = {"": (0, 0), "<failure/>": (1, 0), "<skipped/>": (0, 1)}[outcome]
        (self.results / "TEST.xml").write_text(f'<testsuite tests="1" failures="{tag[0]}" errors="0" skipped="{tag[1]}"><testcase classname="sdk.Test" name="{name}">{outcome}</testcase></testsuite>')

    def report(self):
        with patch.object(official_report, "INVENTORY_SHA256", self.digest):
            return official_report.report(self.inventory, self.mapping, self.results)

    def test_full_exact_passing_evidence(self):
        self.assertEqual(self.report()["cases"][self.row["test_id"]]["status"], "passed")

    def test_report_uses_inventory_verified_by_digest(self):
        raw = self.inventory.read_bytes()
        inventory = Mock(spec=Path)
        inventory.read_bytes.return_value = raw
        inventory.open.return_value = io.StringIO(raw.decode("utf-8").replace("audited assertion", "unverified reason"), newline="")

        with patch.object(official_report, "INVENTORY_SHA256", self.digest):
            result = official_report.report(inventory, self.mapping, self.results)

        self.assertEqual(result["cases"][self.row["test_id"]]["reason"], "audited assertion")

    def test_missing_partial_skipped_failed_and_mismatched(self):
        self.write_mapping([])
        self.assertEqual(self.report()["cases"][self.row["test_id"]]["status"], "unmapped")
        self.entry["scope"] = "partial"
        self.write_mapping([self.entry])
        self.assertEqual(self.report()["cases"][self.row["test_id"]]["status"], "partial")
        self.entry["scope"] = "full"
        self.write_mapping([self.entry])
        for xml, expected in [("<skipped/>", "skipped"), ("<failure/>", "failed")]:
            self.xml(xml)
            self.assertEqual(self.report()["cases"][self.row["test_id"]]["status"], expected)
        self.xml(name="other")
        self.assertEqual(self.report()["cases"][self.row["test_id"]]["status"], "missing")

    def test_invalid_duplicate_unknown_stale_and_ambiguous_inputs(self):
        for entries in ([self.entry, self.entry], [dict(self.entry, test_id="bogus")], [dict(self.entry, file_sha256="b" * 64)]):
            self.write_mapping(entries)
            with self.assertRaises(ValueError): self.report()
        self.write_mapping([self.entry])
        (self.results / "other.xml").write_text((self.results / "TEST.xml").read_text())
        with self.assertRaises(ValueError): self.report()
        (self.results / "other.xml").unlink()
        self.inventory.write_text(self.inventory.read_text() + "extra")
        with self.assertRaises(ValueError): self.report()

    def test_multiple_assertions_and_exclusions(self):
        self.entry["assertions"].append({"assertion": "returns metadata", "tests": [{"class": "sdk.Test", "test": "metadata"}]})
        self.entry["exclusions"] = [{"assertion": "server internal state", "reason": "Core implementation detail"}]
        self.write_mapping([self.entry])
        self.assertEqual(self.report()["cases"][self.row["test_id"]]["status"], "missing")
        self.entry["exclusions"].append({"assertion": "returns bytes", "reason": "contradiction"})
        self.write_mapping([self.entry])
        with self.assertRaises(ValueError): self.report()

    def test_duplicate_inventory_and_malformed_xml(self):
        self.write_inventory([self.row, self.row])
        with self.assertRaises(ValueError): self.report()
        self.write_inventory([self.row])
        (self.results / "TEST.xml").write_text('<testsuite tests="0" failures="0" errors="0" skipped="0"><testcase classname="sdk.Test" name="reads"/></testsuite>')
        with self.assertRaises(ValueError): self.report()

    def test_repository_full_mapping_passes_with_required_test(self):
        root = Path(official_report.__file__).resolve().parents[2]
        self.xml(name="namingDocumentsAsksForDocumentsAlone")
        xml = self.results / "TEST.xml"
        xml.write_text(xml.read_text().replace("sdk.Test", "jp.ydog.herdr.kt.conformance.PinnedCoreEventsContractTest"))
        result = official_report.report(root / "docs/inventory/official-tests.tsv", root / "scripts/conformance/official-evidence.json", self.results)
        case = result["cases"]["Core:crates/herdr-core/src/events.rs::naming_documents_alone_asks_for_documents_alone"]
        self.assertEqual(case["status"], "passed")
        self.assertEqual(case["evidence"]["results"][0]["result"], "passed")

    def test_stock_cli_current_inventory_and_physical_omission(self):
        root = Path(official_report.__file__).resolve().parents[2]
        inventory = root / "docs/inventory/official-tests.tsv"
        mapping = root / "scripts/conformance/official-evidence.json"
        entries = json.loads(mapping.read_text())["entries"]
        tests = {(test["class"], test["test"]) for entry in entries for assertion in entry["assertions"] for test in assertion["tests"]}
        import xml.etree.ElementTree as ET
        suite = ET.Element("testsuite", tests=str(len(tests)), failures="0", errors="0", skipped="0")
        for cls, name in sorted(tests):
            ET.SubElement(suite, "testcase", classname=cls, name=name)
        self.results.joinpath("TEST.xml").unlink()
        ET.ElementTree(suite).write(self.results / "mapped.xml")
        empty = ET.Element("testsuite", tests="0", failures="0", errors="0", skipped="0")
        ET.ElementTree(empty).write(self.results / "empty.xml")
        command = [sys.executable, str(Path(official_report.__file__)), "--inventory", str(inventory), "--results", str(self.results)]
        result = subprocess.run(command, capture_output=True, text=True)
        self.assertEqual(result.returncode, 1, result.stdout)
        statuses = {case["status"] for case in json.loads(result.stdout)["cases"].values()}
        self.assertTrue({"partial", "unmapped"} <= statuses)
        self.results.joinpath("mapped.xml").unlink()
        result = subprocess.run(command, capture_output=True, text=True)
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("missing", {case["status"] for case in json.loads(result.stdout)["cases"].values()})
        self.inventory.write_bytes(inventory.read_bytes() + b" ")
        command[command.index(str(inventory))] = str(self.inventory)
        result = subprocess.run(command, capture_output=True, text=True)
        self.assertEqual(result.returncode, 2)
        self.assertIn("SHA-256 mismatch", json.loads(result.stdout)["error"])

    def test_cli_rejects_unpinned_inventory_as_json(self):
        result = subprocess.run([sys.executable, str(Path(official_report.__file__)), "--inventory", str(self.inventory), "--results", str(self.results), "--mapping", str(self.mapping)], capture_output=True, text=True)
        self.assertEqual(result.returncode, 2)
        self.assertIn("SHA-256 mismatch", json.loads(result.stdout)["error"])

    def test_reviewed_and_unreviewed_cases(self):
        self.row["class"] = "C-reviewed"
        self.write_inventory([self.row])
        self.write_mapping([])
        self.assertEqual(self.report()["cases"][self.row["test_id"]]["status"], "excluded")
        self.row["class"] = "C-unreviewed"
        self.write_inventory([self.row])
        self.assertEqual(self.report()["cases"][self.row["test_id"]]["status"], "unclassified")


if __name__ == "__main__":
    unittest.main()
