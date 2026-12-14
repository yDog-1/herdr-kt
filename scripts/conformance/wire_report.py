#!/usr/bin/env python3
import argparse
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

from junit import junit_results

ROOT = Path(__file__).resolve().parents[2]
CATEGORIES = {'frames', 'events', 'capabilities', 'streams'}


def report(manifest, results):
    if set(manifest) != {'source', 'inventory_complete', 'categories', 'obligations'}:
        raise ValueError('invalid manifest fields')
    source = manifest['source']
    if set(source) != {'commit', 'path', 'sha256'} or not all(isinstance(v, str) and v for v in source.values()) or not re.fullmatch('[0-9a-f]{64}', source['sha256']):
        raise ValueError('invalid source')
    categories = manifest['categories']
    if set(categories) != CATEGORIES or any(type(v) is not bool for v in categories.values()) or type(manifest['inventory_complete']) is not bool:
        raise ValueError('invalid inventory completeness')
    if not isinstance(manifest['obligations'], list) or not manifest['obligations']:
        raise ValueError('empty obligations')
    rows = {}
    for row in manifest['obligations']:
        if set(row) != {'id', 'category', 'description', 'evidence'} or not isinstance(row['id'], str) or not re.fullmatch(r'[a-z0-9]+(?:[.-][a-z0-9]+)+', row['id']) or row['id'] in rows or row['category'] not in categories or not isinstance(row['description'], str) or not row['description'].strip() or not isinstance(row['evidence'], list):
            raise ValueError('invalid or duplicate obligation')
        evidence = []
        seen = set()
        for entry in row['evidence']:
            if set(entry) != {'class', 'test', 'scope', 'assertion'} or any(not isinstance(v, str) or not v.strip() for v in entry.values()) or entry['scope'] not in ('full', 'partial'):
                raise ValueError('invalid evidence')
            key = (entry['class'], entry['test'])
            if key in seen:
                raise ValueError('duplicate evidence')
            seen.add(key)
            evidence.append(dict(entry, result=results.get(key, 'missing')))
        status = ('unmapped' if not evidence else 'incomplete' if any(e['result'] != 'passed' for e in evidence) else 'partial' if any(e['scope'] == 'partial' for e in evidence) else 'passed')
        rows[row['id']] = {'category': row['category'], 'description': row['description'], 'status': status, 'evidence': evidence}
    blockers = ([] if manifest['inventory_complete'] else ['inventory incomplete'])
    blockers += [category + ' inventory incomplete' for category in sorted(categories) if not categories[category]]
    if any(not any(row['category'] == category for row in rows.values()) for category in categories if categories[category]):
        raise ValueError('complete category has no obligations')
    return {'source': source, 'categories': categories, 'blockers': blockers, 'obligations': rows}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--manifest', type=Path, default=ROOT / 'scripts/conformance/wire-evidence.json')
    parser.add_argument('--results', type=Path, required=True)
    parser.add_argument('--unit-results', type=Path)
    args = parser.parse_args()
    try:
        results = junit_results(args.results)
        if args.unit_results is not None:
            unit = junit_results(args.unit_results)
            if results.keys() & unit.keys():
                raise ValueError('duplicate JUnit identity across Core and unit reports')
            results.update(unit)
        output = report(json.loads(args.manifest.read_text()), results)
        print(json.dumps(output, indent=2))
        return int(bool(output['blockers']) or any(row['status'] != 'passed' for row in output['obligations'].values()))
    except (OSError, ValueError, KeyError, TypeError, ET.ParseError) as error:
        print(json.dumps({'error': str(error)}))
        return 2


if __name__ == '__main__':
    sys.exit(main())
