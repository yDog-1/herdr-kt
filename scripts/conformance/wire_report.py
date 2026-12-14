#!/usr/bin/env python3
import argparse
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
CATEGORIES = {'frames', 'events', 'capabilities', 'streams'}


def results_at(path):
    files = sorted(path.glob('*.xml'))
    if not files:
        raise ValueError('no JUnit XML files')
    results = {}
    for file in files:
        suite = ET.parse(file).getroot()
        if suite.tag != 'testsuite':
            raise ValueError('invalid testsuite root')
        counts = dict.fromkeys(('tests', 'failures', 'errors', 'skipped'), 0)
        for case in suite:
            if case.tag == 'properties' and all(item.tag == 'property' and not list(item) for item in case):
                continue
            if case.tag in ('system-out', 'system-err') and not list(case):
                continue
            if case.tag != 'testcase':
                raise ValueError('invalid testsuite child')
            key = (case.get('classname'), case.get('name'))
            if not all(key) or key in results or 'status' in case.attrib:
                raise ValueError('invalid or duplicate testcase: ' + repr(key))
            outcomes = [item.tag for item in case]
            if len(outcomes) > 1 or any(x not in ('failure', 'error', 'skipped') for x in outcomes) or any(list(x) for x in case):
                raise ValueError('invalid testcase outcome: ' + repr(key))
            outcome = outcomes[0] if outcomes else 'passed'
            counts['tests'] += 1
            if outcome != 'passed':
                counts[{'failure': 'failures', 'error': 'errors', 'skipped': 'skipped'}[outcome]] += 1
            results[key] = 'failed' if outcome in ('failure', 'error') else outcome
        for name, count in counts.items():
            value = suite.get(name, '')
            if not value.isascii() or not value.isdecimal() or int(value) != count:
                raise ValueError('invalid testsuite count: ' + name)
    return results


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
    args = parser.parse_args()
    try:
        output = report(json.loads(args.manifest.read_text()), results_at(args.results))
        print(json.dumps(output, indent=2))
        return int(bool(output['blockers']) or any(row['status'] != 'passed' for row in output['obligations'].values()))
    except (OSError, ValueError, KeyError, TypeError, ET.ParseError) as error:
        print(json.dumps({'error': str(error)}))
        return 2


if __name__ == '__main__':
    sys.exit(main())
