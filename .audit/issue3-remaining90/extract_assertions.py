#!/usr/bin/env python3
"""List every assertion statement per Rust test, with line numbers.

Syntax-based, like docs/inventory/generate.py: it does not compile Rust. It
brace-matches test bodies while skipping strings, char literals, and comments,
then records each `assert*` statement with its 1-based line number, the assert
statements inside helpers in the same file, and the lines that call the
asserting helpers from `tests/common/mod.rs`.
"""
import argparse
import json
import pathlib
import re

ATTR = re.compile(r'#\[(?:tokio::)?test(?:\s*\([^]]*\))?\s*\]')
FN = re.compile(r'\bfn\s+([A-Za-z_][A-Za-z0-9_]*)')
ASSERT = re.compile(r'\b(?:assert|assert_eq|assert_ne|assert_matches|debug_assert\w*)\s*!')
HELPER_CALL = re.compile(
    r'\b(?:json|err|wait_until|wait_until_for|gone|started|text|pid_alive|shows)\s*\('
)


def skip(text, i):
    ch = text[i]
    if text[i:i + 2] == '//':
        end = text.find('\n', i)
        return len(text) if end < 0 else end
    if text[i:i + 2] == '/*':
        depth, i = 1, i + 2
        while i < len(text) and depth:
            if text[i:i + 2] == '/*':
                depth, i = depth + 1, i + 2
            elif text[i:i + 2] == '*/':
                depth, i = depth - 1, i + 2
            else:
                i += 1
        return i
    if ch == '"':
        hashes = 0
        k = i - 1
        while k >= 0 and text[k] == '#':
            hashes += 1
            k -= 1
        if k >= 0 and text[k] == 'r' and (k == 0 or not (text[k - 1].isalnum() or text[k - 1] == '_')):
            closing = '"' + '#' * hashes
            end = text.find(closing, i + 1)
            return len(text) if end < 0 else end + len(closing)
        i += 1
        while i < len(text):
            if text[i] == '\\':
                i += 2
            elif text[i] == '"':
                return i + 1
            else:
                i += 1
        return i
    if ch == "'":
        if i + 2 < len(text) and (text[i + 1] == '\\' or text[i + 2] == "'"):
            j = i + 1
            while j < len(text):
                if text[j] == '\\':
                    j += 2
                elif text[j] == "'":
                    return j + 1
                else:
                    j += 1
            return j
        return i + 1
    return i + 1


def body_of(text, open_index):
    depth, i = 0, open_index
    while i < len(text):
        ch = text[i]
        if ch in '/"\'':
            j = skip(text, i)
            if j > i:
                i = j
                continue
        if ch == '{':
            depth += 1
        elif ch == '}':
            depth -= 1
            if depth == 0:
                return open_index + 1, i
        i += 1
    raise ValueError('unbalanced braces')


def line_of(text, index):
    return text.count('\n', 0, index) + 1


def scan(text, start, end):
    """Return (assert statements, asserting-helper call lines)."""
    found, calls, i = [], [], start
    while i < end:
        ch = text[i]
        if ch in '/"\'':
            j = skip(text, i)
            if j > i:
                i = j
                continue
        match = ASSERT.match(text, i)
        if match and (i == 0 or not (text[i - 1].isalnum() or text[i - 1] in '_.')):
            close = match.end() - 1
            depth, j = 0, close
            while j < end:
                c = text[j]
                if c in '/"\'':
                    k = skip(text, j)
                    if k > j:
                        j = k
                        continue
                if c == '(':
                    depth += 1
                elif c == ')':
                    depth -= 1
                    if depth == 0:
                        break
                j += 1
            found.append((line_of(text, i), ' '.join(text[i:j + 1].split())[:180]))
            i = j + 1
            continue
        call = HELPER_CALL.match(text, i)
        if call and (i == 0 or text[i - 1] != '_' and not text[i - 1].isalnum()):
            calls.append((line_of(text, i), call.group(0).rstrip('(').strip()))
        i += 1
    return found, calls


def attrs_above(text, index):
    """Attribute lines directly above a declaration."""
    lines = text[:index].split('\n')
    collected, seen = [], 0
    for line in reversed(lines[:-1] if lines else []):
        stripped = line.strip()
        if not stripped:
            seen += 1
            if seen > 1:
                break
            continue
        if stripped.startswith('#[') or stripped.startswith('///') or stripped.startswith('#!['):
            collected.append(stripped)
            seen = 0
            continue
        break
    return '\n'.join(reversed(collected))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('source')
    parser.add_argument('--json', action='store_true')
    args = parser.parse_args()
    text = pathlib.Path(args.source).read_text(errors='replace')
    tests, helpers = {}, {}
    for match in FN.finditer(text):
        name = match.group(1)
        open_index = text.find('{', match.end())
        if open_index < 0:
            continue
        try:
            start, end = body_of(text, open_index)
        except ValueError:
            continue
        assertions, calls = scan(text, start, end)
        entry = {
            'line': line_of(text, match.start()),
            'end_line': line_of(text, end),
            'body_start': start,
            'body_end': end,
            'assertions': assertions,
            'helper_calls': calls,
        }
        if ATTR.search(attrs_above(text, match.start())):
            tests[name] = entry
        elif assertions:
            helpers[name] = entry
    for name, entry in tests.items():
        body = text[entry['body_start']:entry['body_end']]
        call_lines = list(entry['helper_calls'])
        for helper in helpers:
            for match in re.finditer(r'\b' + re.escape(helper) + r'\s*\(', body):
                line = line_of(text, entry['body_start'] + match.start())
                if (line, helper) not in call_lines:
                    call_lines.append((line, helper))
        entry['helper_calls'] = sorted(call_lines)
    result = {'source': args.source, 'tests': tests, 'helpers': helpers}
    if args.json:
        print(json.dumps(result, indent=1, sort_keys=True))
        return
    for name in sorted(tests):
        entry = tests[name]
        print(f'## {name} lines {entry["line"]}-{entry["end_line"]}')
        for line, snippet in entry['assertions']:
            print(f'  assert {line}: {snippet}')
        for line, helper in entry['helper_calls']:
            print(f'  helper {line}: {helper}()')
        body = text[entry['body_start']:entry['body_end']]
        for helper in sorted(helpers):
            if re.search(r'\b' + re.escape(helper) + r'\s*\(', body):
                data = helpers[helper]
                pairs = '; '.join(f'{line}: {snip}' for line, snip in data['assertions'])
                print(f'  local-helper {helper} lines {data["line"]}-{data["end_line"]}: {pairs}')
        print()


if __name__ == '__main__':
    main()
