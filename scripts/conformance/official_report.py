#!/usr/bin/env python3
import argparse
import csv
import hashlib
import json
import re
import sys
import xml.etree.ElementTree as ET
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
INVENTORY_SHA256 = "0473c26cb5b04a0ad120f7734b9b69160161b5d49a93ff99639dcdc67077ebe3"
FIELDS = ("source", "test_id", "file", "function", "file_sha256", "class", "exclusion_or_action_reason", "cfg", "ignored", "upstream_result", "kotlin_test_id")


def unique_object(pairs):
    obj = {}
    for key, value in pairs:
        if key in obj:
            raise ValueError("duplicate JSON key: " + key)
        obj[key] = value
    return obj


def text(value):
    return isinstance(value, str) and bool(value.strip()) and value == value.strip()


def exact(obj, fields):
    return isinstance(obj, dict) and set(obj) == set(fields)


def inventory_rows(path, digest):
    raw = path.read_bytes()
    if hashlib.sha256(raw).hexdigest() != digest:
        raise ValueError("inventory SHA-256 mismatch")
    with path.open(encoding="utf-8", newline="") as stream:
        reader = csv.DictReader(stream, delimiter="\t", strict=True)
        if reader.fieldnames != list(FIELDS):
            raise ValueError("invalid inventory header")
        rows = {}
        for row in reader:
            if None in row or any(not text(row[k]) for k in FIELDS):
                raise ValueError("invalid inventory row")
            key = row["test_id"]
            if row["source"] not in ("Core", "App") or key != row["source"] + ":" + row["file"] + "::" + row["function"] or not re.fullmatch(r"[0-9a-f]{64}", row["file_sha256"]) or key in rows:
                raise ValueError("invalid or duplicate inventory identity: " + key)
            rows[key] = row
    if not rows:
        raise ValueError("empty inventory")
    return rows


def evidence_rows(path, rows):
    data = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique_object)
    if not exact(data, ("version", "entries")) or type(data["version"]) is not int or data["version"] != 1 or not isinstance(data["entries"], list):
        raise ValueError("invalid mapping format")
    entries = {}
    for entry in data["entries"]:
        if not exact(entry, ("test_id", "file_sha256", "scope", "assertions", "exclusions")) or not all(text(entry[k]) for k in ("test_id", "file_sha256", "scope")):
            raise ValueError("invalid mapping entry")
        key = entry["test_id"]
        if key not in rows or key in entries or rows[key]["class"] not in ("A", "B", "B-ignored") or entry["file_sha256"] != rows[key]["file_sha256"] or entry["scope"] not in ("full", "partial"):
            raise ValueError("unknown, duplicate or stale mapping: " + key)
        if not isinstance(entry["assertions"], list) or not entry["assertions"] or not isinstance(entry["exclusions"], list):
            raise ValueError("invalid assertions or exclusions: " + key)
        descriptions = set()
        for item in entry["assertions"]:
            if not exact(item, ("assertion", "tests")) or not text(item["assertion"]) or item["assertion"] in descriptions or not isinstance(item["tests"], list) or not item["tests"]:
                raise ValueError("invalid assertion: " + key)
            descriptions.add(item["assertion"])
            identities = set()
            for test in item["tests"]:
                if not exact(test, ("class", "test")) or not all(text(test[k]) for k in ("class", "test")) or (test["class"], test["test"]) in identities:
                    raise ValueError("invalid test identity: " + key)
                identities.add((test["class"], test["test"]))
        for item in entry["exclusions"]:
            if not exact(item, ("assertion", "reason")) or not all(text(item[k]) for k in ("assertion", "reason")) or item["assertion"] in descriptions:
                raise ValueError("invalid excluded assertion: " + key)
            descriptions.add(item["assertion"])
        entries[key] = entry
    return entries


def junit_results(path):
    files = sorted(path.glob("*.xml"))
    if not path.is_dir() or not files:
        raise ValueError("no JUnit XML files")
    results = {}
    for file in files:
        suite = ET.parse(file).getroot()
        if suite.tag != "testsuite":
            raise ValueError("invalid testsuite: " + str(file))
        counts = Counter(tests=0, failures=0, errors=0, skipped=0)
        for case in suite:
            if case.tag == "properties" and all(c.tag == "property" and not list(c) for c in case):
                continue
            if case.tag in ("system-out", "system-err") and not list(case):
                continue
            if case.tag != "testcase":
                raise ValueError("invalid testsuite child: " + case.tag)
            key = (case.get("classname"), case.get("name"))
            outcomes = [child.tag for child in case]
            if not all(text(k) for k in key) or key in results or "status" in case.attrib or len(outcomes) > 1 or any(x not in ("failure", "error", "skipped") for x in outcomes) or any(list(x) for x in case):
                raise ValueError("invalid or ambiguous testcase: " + repr(key))
            outcome = outcomes[0] if outcomes else "passed"
            counts["tests"] += 1
            if outcome != "passed":
                counts[{"failure": "failures", "error": "errors", "skipped": "skipped"}[outcome]] += 1
            results[key] = "failed" if outcome in ("failure", "error") else outcome
        for name in ("tests", "failures", "errors", "skipped"):
            value = suite.get(name, "")
            if not value.isascii() or not value.isdecimal() or int(value) != counts[name]:
                raise ValueError("invalid testsuite count: " + str(file) + " " + name)
    return results


def report(inventory, mapping, results, digest=INVENTORY_SHA256):
    rows = inventory_rows(inventory, digest)
    entries = evidence_rows(mapping, rows)
    junit = junit_results(results)
    cases = {}
    for key, row in rows.items():
        classification = row["class"]
        evidence = entries.get(key)
        if classification == "C-reviewed":
            status = "excluded"
        elif classification not in ("A", "B", "B-ignored"):
            status = "unclassified"
        elif evidence is None:
            status = "unmapped"
        else:
            checks = [dict(test, result=junit.get((test["class"], test["test"]), "missing")) for assertion in evidence["assertions"] for test in assertion["tests"]]
            statuses = {check["result"] for check in checks}
            status = next((s for s in ("failed", "skipped", "missing") if s in statuses), "partial" if evidence["scope"] == "partial" else "passed")
            evidence = dict(evidence, results=checks)
        cases[key] = {"class": classification, "status": status, "reason": row["exclusion_or_action_reason"], "evidence": evidence}
    return {"inventory_sha256": digest, "counts": dict(sorted(Counter(case["status"] for case in cases.values()).items())), "cases": cases}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--inventory", type=Path, required=True)
    parser.add_argument("--results", type=Path, required=True)
    parser.add_argument("--mapping", type=Path, default=ROOT / "scripts/conformance/official-evidence.json")
    args = parser.parse_args()
    try:
        output = report(args.inventory, args.mapping, args.results)
    except (OSError, ValueError, csv.Error, UnicodeError, ET.ParseError) as error:
        print(json.dumps({"error": str(error)}))
        return 2
    print(json.dumps(output, indent=2))
    return int(any(case["status"] not in ("passed", "excluded") for case in output["cases"].values()))


if __name__ == "__main__":
    sys.exit(main())
