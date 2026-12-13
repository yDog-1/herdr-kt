#!/usr/bin/env python3
"""Apply the independent review's text fixes to the three fragments.

Idempotent. Each fix names the review defect it closes.
"""
import json
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parents[2]
FRAGMENTS = ROOT / '.audit/issue3-remaining90'
SOURCE = pathlib.Path('/tmp/herdr-core-inventory-task00/crates/herdr-core/tests')

SCOPES = {
    'keep': (
        'all 19 keep.rs tests; the 18 earlier decisions are unchanged and the one keyword-B row is '
        'reviewed here'
    ),
    'machines': (
        '17 of 20 machines.rs tests: the 15 earlier C-unreviewed decisions plus the 2 keyword-B rows '
        'added here; the other 3 rows are SHA-bound in the audited table and absent here'
    ),
    'windows': (
        'all 42 windows.rs tests: the 37 earlier decisions plus the 5 keyword-B rows added here'
    ),
}


def marker(test, predicate):
    for item in test['markers']:
        if predicate(item):
            return item
    raise SystemExit('marker not found')


def main():
    keep = json.loads((FRAGMENTS / 'keep.fragment.json').read_text())
    pending = keep['tests']['pending_programs_refuse_input_and_attach_and_can_be_killed']
    marker(
        pending,
        lambda m: m['class'] == 'B' and 'assert_pending_input' in m['assertion'],
    )['assertion'] = (
        'terminal.send, terminal.keys, terminal.interrupt, and terminal.attach fail with error kind '
        '`unavailable` while the replacement shell is still pending (assert_pending_input, called at '
        'line 230, asserts line 222)'
    )
    marker(
        pending,
        lambda m: m['class'] == 'C-reviewed' and 'assert_pending_input' in m['assertion'],
    )['assertion'] = (
        'the same errors carry the message text `lost, waiting for its new shell` '
        '(assert_pending_input, called at line 230, asserts line 223)'
    )

    machines = json.loads((FRAGMENTS / 'machines.fragment.json').read_text())
    localized = machines['tests']['localized_windows_shells_connect_to_an_installed_core']
    for call in localized['helper_calls']:
        if call['lines'] == [159]:
            call['check'] = 'machine.rm accepts removal of the added machine; its result is not asserted'

    windows = json.loads((FRAGMENTS / 'windows.fragment.json').read_text())

    non_ascii = windows['tests']['attach_types_non_ascii_text_unchanged']
    for call in non_ascii['helper_calls']:
        if call['lines'] == [344]:
            call['check'] = (
                'terminal.send delivers é to the outer attach terminal; its result is not asserted, '
                'and the wait result on line 345 supplies exit_code'
            )
    arrived = marker(non_ascii, lambda m: m['class'] == 'B' and 346 in m.get('lines', []))
    arrived['assertion'] = 'the inner program read the sent character unchanged, observed as code page 437 byte 233'
    arrived['boundary'] = 'public terminal.send text fidelity through attach'
    if not any(m['class'] == 'C-reviewed' and 346 in m.get('lines', []) for m in non_ascii['markers']):
        non_ascii['markers'].append({
            'class': 'C-reviewed',
            'assertion': 'the exact value is 233 because the Windows console maps é in code page 437',
            'boundary': 'Windows console code page conversion inside Core, not an SDK encoding promise',
            'lines': [346],
        })

    connect = windows['tests']['connect_answers_a_caller_that_is_done_sending']
    first_reply = marker(connect, lambda m: m['class'] == 'B' and 473 in m.get('lines', []))
    first_reply['assertion'] = 'each request gets one reply with id 1 after the input ends'
    first_reply['boundary'] = (
        'line-framed JSON-RPC request/reply discipline on the public session transport; the two stdin '
        'forms (pipe and file) are CLI plumbing'
    )

    run_waits = windows['tests']['run_waits_and_returns_the_output_and_exit_code']
    marker(run_waits, lambda m: m['class'] == 'B' and 621 in m.get('lines', []))['boundary'] = (
        'public terminal.run RunResult.output text, relayed on CLI stdout'
    )
    run_waits['name_checked'] = (
        'name says run waits and returns the output and exit code; the body asserts CLI stdout '
        'contains hello, which relays the public RunResult.output, and the CLI exits 3, which is the '
        'process status rather than the typed WaitResult.exit_code'
    )

    import subprocess
    import sys

    extracted = json.loads(subprocess.run(
        [sys.executable, str(FRAGMENTS / 'extract_assertions.py'), str(SOURCE / 'windows.rs'), '--json'],
        check=True, capture_output=True, text=True,
    ).stdout)
    source_text = (SOURCE / 'windows.rs').read_text()
    shows_text = {}
    for match in re.finditer(r'\.shows\(\s*&[A-Za-z_][A-Za-z0-9_]*\s*,\s*"([^"]*)"\s*\)', source_text):
        shows_text[source_text.count('\n', 0, match.start()) + 1] = match.group(1)
    for name, data in extracted['tests'].items():
        test = windows['tests'].get(name)
        if test is None:
            continue
        listed = {line for call in test.get('helper_calls', []) for line in call.get('lines', [])}
        for line, helper in data['helper_calls']:
            if helper != 'shows' or line in listed:
                continue
            text = shows_text.get(line, '')
            test.setdefault('helper_calls', []).append({
                'helper': 'shows',
                'lines': [line],
                'check': f'waits until the terminal shows "{text}"; readiness fixture, not a behavior assertion',
            })
            listed.add(line)

    for stem, fragment in (('keep', keep), ('machines', machines), ('windows', windows)):
        fragment['scope'] = SCOPES[stem]
        (FRAGMENTS / f'{stem}.fragment.json').write_text(
            json.dumps(fragment, indent=1, ensure_ascii=False) + '\n'
        )
        print(f'{stem}: scope updated, {len(fragment["tests"])} tests')


if __name__ == '__main__':
    main()
