#!/usr/bin/env python3
"""Per-file class counts for the 90-case sweep, read from the manifest."""
import collections
import csv
import pathlib

FILES = ('ghosts', 'distribution', 'machines', 'keep', 'windows')
manifest = pathlib.Path('docs/inventory/official-tests.tsv')
rows = list(csv.DictReader(manifest.open(encoding='utf-8', newline=''), delimiter='\t'))
counts = collections.Counter(row['class'] for row in rows)
print('all rows:', dict(sorted(counts.items())))
for stem in FILES:
    file = f'crates/herdr-core/tests/{stem}.rs'
    subset = [row for row in rows if row['file'] == file]
    per_file = collections.Counter(row['class'] for row in subset)
    review = sum(1 for row in subset if 'assertion-level decisions' in row['exclusion_or_action_reason'])
    print(f'{stem}: {dict(sorted(per_file.items()))} assertion-level={review}')
