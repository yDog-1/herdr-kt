#!/usr/bin/env python3
"""Turn a reviewed decision fragment into generate.py entries and its regression.

Idempotent: applying the same fragment twice leaves one copy of each entry.

  python3 splice_fragment.py apply <fragment.json>
  python3 splice_fragment.py emit-test <fragment.json> > /tmp/test.txt
"""
import json
import pathlib
import re
import sys

GENERATOR = pathlib.Path('/home/ydog-1/.local/share/ghq/github.com/yDog-1/herdr-kt.task-00-inventory/docs/inventory/generate.py')
TABLE_START = '    assertion_level_core_tests = {'
NEXT_TABLE = '    }\n    audited_core_tests = {'


def quote(text):
    return "'" + str(text).replace('\\', '\\\\').replace("'", "\\'") + "'"


def entry(path, name, sha, markers):
    lines = [
        f"        {quote(path + '::' + name)}: (",
        f"            {quote(sha)},",
        "            [",
    ]
    for marker in markers:
        lines.append(f"                ({quote(marker['class'])}, {quote(marker['assertion'])}, {quote(marker['boundary'])}),")
    lines += ["            ],", "        ),"]
    return '\n'.join(lines) + '\n'


def load(fragment_path):
    fragment = json.loads(pathlib.Path(fragment_path).read_text())
    if 'sha256' not in fragment:
        import csv
        manifest = pathlib.Path('/home/ydog-1/.local/share/ghq/github.com/yDog-1/herdr-kt.task-00-inventory/docs/inventory/official-tests.tsv')
        with manifest.open(encoding='utf-8', newline='') as stream:
            for row in csv.DictReader(stream, delimiter='\t'):
                if row['file'] == fragment['source']:
                    fragment['sha256'] = row['file_sha256']
                    break
        if 'sha256' not in fragment:
            raise SystemExit(f"{fragment['source']} is not in the manifest")
    return fragment


def apply(fragment_path):
    fragment = load(fragment_path)
    source = fragment['source']
    text = GENERATOR.read_text()
    start = text.index(TABLE_START) + len(TABLE_START)
    end = text.index(NEXT_TABLE)
    table = text[start:end]
    blocks = []
    for name in sorted(fragment['tests']):
        data = fragment['tests'][name]
        markers = data.get('markers', [])
        block = entry(source, name, fragment['sha256'], markers)
        pattern = re.compile(r"        '" + re.escape(source + '::' + name) + r"': \(\n.*?^        \),\n", re.M | re.S)
        table, count = pattern.subn('', table)
        if count > 1:
            raise SystemExit(f'{name}: {count} existing entries, refusing to guess')
        blocks.append(block)
    table = table.rstrip('\n') + '\n' + ''.join(blocks)
    GENERATOR.write_text(text[:start] + table + text[end:])
    print(f'applied {len(blocks)} entries for {source}')


def emit_test(fragment_path):
    fragment = load(fragment_path)
    source = fragment['source']
    stem = pathlib.Path(source).stem
    tests = fragment['tests']
    name = f'test_issue3_{stem}_remaining_assertions_are_source_bound_and_fail_closed'
    entries = []
    for test in sorted(tests):
        markers = tests[test].get('markers', [])
        tuples = '\n'.join(
            '                (' + ', '.join(quote(m[k]) for k in ('class', 'assertion', 'boundary')) + '),'
            for m in markers
        )
        entries.append(f'            {quote(test)}: (\n{tuples}\n            ),')
    print(f'''
    def {name}(self):
        import csv
        import hashlib

        decisions = {{
{chr(10).join(entries)}
        }}
        names = tuple(decisions)
        source_text = "\\n".join(f"#[test] fn {{name}}() {{{{}}}}" for name in names) + "\\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core.joinpath(*{quote(source)}.split("/"))
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace({quote(fragment['sha256'])}, source_sha256),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {{row["function"]: row for row in csv.DictReader(manifest, delimiter="\\t")}}

            rows = generate()
            for name, assertions in decisions.items():
                row = rows[name]
                self.assertEqual(row["file_sha256"], source_sha256, name)
                self.assertEqual(row["class"], "B" if any(item[0] == "B" for item in assertions) else "C-reviewed", name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)
                self.assertIn("bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8", row["exclusion_or_action_reason"], name)
                for classification, evidence, boundary in assertions:
                    self.assertIn(f"[{{classification}}] {{evidence}}: {{boundary}}", row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "#[test] fn changed_source() {{}}\\n", encoding="utf-8")
            rows = generate()
            for name in names:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)
''')


if __name__ == '__main__':
    command, path = sys.argv[1], sys.argv[2]
    {'apply': apply, 'emit-test': emit_test}[command](path)
