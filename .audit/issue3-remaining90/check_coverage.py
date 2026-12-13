#!/usr/bin/env python3
"""Check that a decision fragment covers every assertion line in a test file.

A fragment is the JSON form of one file's assertion-level decisions:

  {
    "source": "crates/herdr-core/tests/ghosts.rs",
    "tests": {
      "<test name>": {
        "name_checked": "what the name implies and whether the body asserts it",
        "markers": [
          {"class": "B" | "C-reviewed", "assertion": "...", "boundary": "...",
           "lines": [61], "helpers": [270]}
        ],
        "helper_calls": [
          {"helper": "gone", "lines": [292], "check": "every process it started ended"}
        ]
      }
    }
  }

A marker may carry its assertion through a helper call (`json`, `err`,
`wait_until`, `gone`, `started`, `text`) by naming that call line in
`helpers`. It fails when a test is missing, an `assert*` statement line has no
marker, a marker names a line that is not an assertion statement, a helper call
is unlisted, or a marker is malformed. This is the gate against the earlier
assertion-omission defects.
"""
import argparse
import json
import pathlib
import subprocess
import sys

EXTRACT = pathlib.Path(__file__).with_name('extract_assertions.py')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('source')
    parser.add_argument('fragment')
    args = parser.parse_args()
    extracted = json.loads(subprocess.run(
        [sys.executable, str(EXTRACT), args.source, '--json'],
        check=True, capture_output=True, text=True,
    ).stdout)
    fragment = json.loads(pathlib.Path(args.fragment).read_text())
    problems = []

    test_names = set(extracted['tests'])
    fragment_names = set(fragment.get('tests', {}))
    complete = fragment.get('complete', True)
    expected = fragment.get('expected_tests')
    if expected is None:
        problems.append('expected_tests is missing; a deleted test entry could pass')
    elif expected != len(fragment_names):
        problems.append(f'expected_tests {expected} does not match {len(fragment_names)} fragment entries; a test entry was dropped')
    for name in sorted(test_names - fragment_names):
        if complete:
            problems.append(f'{name}: missing from the fragment')
    for name in sorted(fragment_names - test_names):
        problems.append(f'{name}: not a test in {args.source}')

    fixtures = set(fragment.get('fixture_helpers', []))
    if fixtures and not str(fragment.get('fixture_helpers_reason', '')).strip():
        problems.append('fixture_helpers listed without fixture_helpers_reason')
    for helper in sorted(fixtures):
        if helper not in extracted['helpers']:
            problems.append(f'fixture helper {helper} is not an assert-bearing helper in the source')

    for name in sorted(test_names & fragment_names):
        data = extracted['tests'][name]
        decision = fragment['tests'][name]
        assert_lines = {line for line, _ in data['assertions']}
        by_line = {}
        for line, helper in data['helper_calls']:
            by_line.setdefault(line, set()).add(helper)
        call_lines = set(by_line)
        markers = decision.get('markers', [])
        if not markers:
            problems.append(f'{name}: no markers')
        covered, covered_calls = [], []
        for index, marker in enumerate(markers):
            cls = marker.get('class')
            if cls not in ('A', 'B', 'C-reviewed'):
                problems.append(f'{name}: marker {index} has class {cls!r}')
            for key in ('assertion', 'boundary'):
                if not str(marker.get(key, '')).strip():
                    problems.append(f'{name}: marker {index} has empty {key}')
            lines = marker.get('lines') or []
            helpers = marker.get('helpers') or []
            if not lines and not helpers:
                problems.append(f'{name}: marker {index} names no assertion line or helper call')
            covered.extend(lines)
            covered_calls.extend(helpers)
        for line in sorted(set(covered)):
            if line not in assert_lines:
                problems.append(f'{name}: marker line {line} is not an assertion statement')
        for line in sorted(set(covered_calls) - call_lines):
            problems.append(f'{name}: marker helper line {line} is not an asserting helper call')
        for line in sorted(assert_lines - set(covered)):
            snippet = next(s for l, s in data['assertions'] if l == line)
            problems.append(f'{name}: assertion line {line} uncovered: {snippet[:80]}')
        listed_calls = []
        for call in decision.get('helper_calls', []):
            if not str(call.get('check', '')).strip():
                problems.append(f'{name}: helper call line {call.get("lines")} has no check text')
            listed_calls.extend(call.get('lines') or [])
        for line in sorted(set(listed_calls) - call_lines):
            problems.append(f'{name}: listed helper line {line} is not an asserting helper call')
        for line in sorted(call_lines - set(listed_calls) - set(covered_calls)):
            if by_line[line] <= fixtures:
                continue
            problems.append(f'{name}: helper call line {line} ({",".join(sorted(by_line[line]))}) unlisted')
        if not str(decision.get('name_checked', '')).strip():
            problems.append(f'{name}: name_checked is empty')

    if problems:
        print(f'FAIL {args.source}: {len(problems)} problems')
        for problem in problems:
            print('  ' + problem)
        return 1
    count = sum(len(extracted['tests'][n]['assertions']) for n in test_names)
    calls = sum(len(extracted['tests'][n]['helper_calls']) for n in test_names)
    print(f'PASS {args.source}: {len(test_names)} tests, {count} assertion lines, {calls} helper calls covered')
    return 0


if __name__ == '__main__':
    sys.exit(main())
