#!/usr/bin/env python3
"""Compare local OpenRPC and wire contracts without fetching upstream sources."""

import argparse
import difflib
import json
import math
import sys
from decimal import Decimal, InvalidOperation
from pathlib import Path


def unique_json_object(pairs):
    obj = {}
    for key, value in pairs:
        if key in obj:
            raise ValueError(f"duplicate JSON key {key!r}")
        obj[key] = value
    return obj


def reject_json_constant(token):
    raise ValueError(f"invalid JSON constant {token!r}")


def parse_json_float(token):
    value = float(token)
    try:
        if math.isfinite(value) and Decimal(str(value)) == Decimal(token):
            return value
    except InvalidOperation:
        pass
    raise ValueError(f"JSON number {token!r} cannot round-trip without losing precision or range")


def load_schema(path):
    text = path.read_text(encoding="utf-8")
    try:
        document = json.loads(
            text,
            object_pairs_hook=unique_json_object,
            parse_constant=reject_json_constant,
            parse_float=parse_json_float,
        )
    except ValueError as error:
        raise ValueError(f"{path}: {error}") from error
    if not isinstance(document, dict) or not isinstance(document.get("methods"), list):
        raise ValueError(f"{path}: expected an object with a methods array")
    methods = {}
    for method in document["methods"]:
        if not isinstance(method, dict) or not isinstance(method.get("name"), str) or not method["name"].strip():
            raise ValueError(f"{path}: each method must have a nonempty string name")
        name = method["name"]
        if name in methods:
            raise ValueError(f"{path}: duplicate method name {name!r}")
        methods[name] = method
    return document, methods


def json_lines(value):
    text = json.dumps(value, indent=2, sort_keys=True) + "\n"
    return text.splitlines(keepends=True)


def show_diff(old, new, old_label, new_label):
    diff = difflib.unified_diff(old, new, fromfile=old_label, tofile=new_label)
    for line in diff:
        if line.endswith("\n"):
            print(line, end="")
        else:
            print(line)
            print(r"\ No newline at end of file")


def compare(old_schema, new_schema, old_wire, new_wire):
    old_doc, old_methods = load_schema(old_schema)
    new_doc, new_methods = load_schema(new_schema)
    with old_wire.open(encoding="utf-8") as old_file, new_wire.open(encoding="utf-8") as new_file:
        old_lines = old_file.readlines()
        new_lines = new_file.readlines()

    changed = False
    for name in sorted(old_methods.keys() | new_methods.keys()):
        if name not in old_methods:
            print(f"Method added: {name!a}")
        elif name not in new_methods:
            print(f"Method removed: {name!a}")
        else:
            old = json_lines(old_methods[name])
            new = json_lines(new_methods[name])
            if old == new:
                continue
            print(f"Method changed: {name!a}")
            show_diff(old, new, "pinned", "candidate")
        changed = True
    for key in sorted((old_doc.keys() | new_doc.keys()) - {"methods"}):
        old = json_lines({key: old_doc[key]} if key in old_doc else {})
        new = json_lines({key: new_doc[key]} if key in new_doc else {})
        if old != new:
            changed = True
            print(f"OpenRPC section changed: {key!a}")
            show_diff(old, new, "pinned", "candidate")
    if old_lines != new_lines:
        changed = True
        print("Wire document changed:")
        show_diff(old_lines, new_lines, str(old_wire), str(new_wire))
    if not changed:
        print("No differences in OpenRPC or wire documents.")
    return int(changed)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("pinned_openrpc", "candidate_openrpc", "pinned_wire", "candidate_wire"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    try:
        return compare(args.pinned_openrpc, args.candidate_openrpc, args.pinned_wire, args.candidate_wire)
    except (OSError, ValueError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
