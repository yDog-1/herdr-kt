#!/usr/bin/env python3
"""Fix the second independent review's defects, in place.

Idempotent. The two prior decisions whose `shows` helper became visible are
rewritten in the generator without moving any other entry.
"""
import importlib.util
import json
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parents[2]
FRAGMENTS = ROOT / '.audit/issue3-remaining90'
SMALL = ROOT / '.audit/issue3-keyword-b'
GENERATOR = ROOT / 'docs/inventory/generate.py'

spec = importlib.util.spec_from_file_location('splice', FRAGMENTS / 'splice_fragment.py')
splice = importlib.util.module_from_spec(spec)
spec.loader.exec_module(splice)

KEEP_NEEDLE = 'kept-env:xterm-256color:truecolor:ghostty:<version>:preserved'
WINDOWS_NEEDLE = 'ENV:1|override|'


def marker_at(test, line):
    return next(m for m in test['markers'] if line in m.get('lines', []))


def insert_before(test, before_line, marker):
    index = next(i for i, m in enumerate(test['markers']) if before_line in m.get('lines', []))
    test['markers'].insert(index, marker)


def main():
    keep = json.loads((FRAGMENTS / 'keep.fragment.json').read_text())
    keep_test = keep['tests']['lost_kept_terminal_restarts_in_place_in_its_last_folder']
    for call in keep_test['helper_calls']:
        if call.get('helper') == 'shows' and call['lines'] == [65]:
            call['check'] = (
                'waits until the attach stream carries the recovered kept terminal\'s preserved '
                f'environment line `{KEEP_NEEDLE}`; Viewer::shows panics if the stream never carries it'
            )
    if not any(m.get('helpers') == [65] for m in keep_test['markers']):
        insert_before(keep_test, 66, {
            'class': 'B',
            'assertion': (
                'the attach stream carries the recovered kept terminal\'s preserved environment line '
                f'`{KEEP_NEEDLE}`'
            ),
            'boundary': (
                'public terminal.attach stream text after holder-loss recovery; the environment values '
                'are Core state, the stream delivery is SDK-observable'
            ),
            'helpers': [65],
        })
    keep['scope'] = (
        'all 19 keep.rs tests; the 18 earlier decisions are unchanged except one added helper listing '
        'and its marker for the recovered environment'
    )

    machines = json.loads((FRAGMENTS / 'machines.fragment.json').read_text())

    windows = json.loads((FRAGMENTS / 'windows.fragment.json').read_text())
    planned = windows['tests']['planned_restarts_preserve_the_environment_for_new_terminals']
    for call in planned['helper_calls']:
        if call.get('helper') == 'shows' and call['lines'] == [778]:
            call['check'] = (
                f'waits until the new terminal\'s output carries `{WINDOWS_NEEDLE}`, the raw '
                'terminal.run env override reaching the program'
            )
    if not any(m.get('helpers') == [778] for m in planned['markers']):
        insert_before(planned, 787, {
            'class': 'C-reviewed',
            'assertion': (
                'the raw terminal.run env override reaches the new terminal\'s program as '
                f'`{WINDOWS_NEEDLE}`'
            ),
            'boundary': 'Core environment handoff to the program; the test\'s other environment facts are C-reviewed',
            'helpers': [778],
        })

    configured = windows['tests']['configured_shell_uses_argv_and_is_read_live_for_new_and_recovered_terminals']
    configured['name_checked'] = configured['name_checked'].replace(
        'the configured-first and configured-recovery output checks ride on s.shows, which the extractor does not record',
        'the configured-first and configured-recovery output checks ride on s.shows calls, now listed as '
        'helper calls with their needles',
    )
    planned['name_checked'] = planned['name_checked'].replace(
        'checks the program saw it with s.shows, which the extractor does not record as an assertion',
        'checks the program saw it with an s.shows call, now listed as a helper call with its needle',
    )

    for stem, fragment in (('keep', keep), ('machines', machines), ('windows', windows)):
        (FRAGMENTS / f'{stem}.fragment.json').write_text(
            json.dumps(fragment, indent=1, ensure_ascii=False) + '\n'
        )

    for stem in ('keep', 'machines', 'windows'):
        path = SMALL / f'{stem}.keyword-b.fragment.json'
        small = json.loads(path.read_text())
        small['complete'] = False
        small['scope'] = (
            f'only the {len(small["tests"])} keyword-B rows for {small["source"]}; the parent fragment '
            'holds the full file'
        )
        path.write_text(json.dumps(small, indent=1, ensure_ascii=False) + '\n')

    # Rewrite the two affected generator entries in place.
    import csv

    manifest_sha = {}
    with (ROOT / 'docs/inventory/official-tests.tsv').open(encoding='utf-8', newline='') as stream:
        for row in csv.DictReader(stream, delimiter='\t'):
            manifest_sha[row['file']] = row['file_sha256']
    text = GENERATOR.read_text()
    for fragment, name in (
        (keep, 'lost_kept_terminal_restarts_in_place_in_its_last_folder'),
        (windows, 'planned_restarts_preserve_the_environment_for_new_terminals'),
    ):
        source = fragment['source']
        sha = manifest_sha[source]
        block = splice.entry(source, name, sha, fragment['tests'][name]['markers'])
        key = re.escape(f"        '{source}::{name}': (\n")
        pattern = re.compile(key + r'.*?^        \),\n', re.M | re.S)
        text, count = pattern.subn(block, text, count=1)
        if count != 1:
            raise SystemExit(f'{name}: {count} entries replaced')
    GENERATOR.write_text(text)
    print('fixed 4 defects, 1 scope clause, and rewrote 2 generator entries in place')


if __name__ == '__main__':
    main()
