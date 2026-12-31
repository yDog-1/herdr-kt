#!/usr/bin/env python3
"""Summarize trusted workflow job outcomes without inferring stable acceptance."""
import json
import os
import re
import sys

REQUIRED = ('candidate', 'build', 'jvm_core', 'ssh_e2e', 'distribution', 'android')
BLOCKERS = {
    'typed_contracts': 'Full parameter, result and real-server RPC coverage has not been established.',
    'compatibility_reliability_security': 'Full supported-environment, reliability and security acceptance remains unverified.',
    'documentation': 'Full KDoc and the published API reference remain incomplete.',
    'upstream_regeneration': 'Upstream regeneration and supported-version regression acceptance remain unverified.',
    'development_evidence': 'Complete per-change Red and Green evidence has not been audited.',
}
SHA = re.compile(r'[0-9a-f]{40}')


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError('duplicate JSON key: ' + key)
        result[key] = value
    return result


def evaluate(sha, needs, attempt=None):
    if attempt is not None and (not isinstance(attempt, str) or not re.fullmatch(r'[1-9][0-9]*', attempt)):
        raise ValueError('expected a positive workflow run attempt')
    if not SHA.fullmatch(sha) or not isinstance(needs, dict):
        raise ValueError('expected full candidate SHA and a workflow needs object')
    jobs = {}
    for name in REQUIRED:
        job = needs.get(name, {'result': 'missing'})
        if not isinstance(job, dict) or job.get('result') not in ('success', 'failure', 'cancelled', 'skipped', 'missing'):
            raise ValueError(f'invalid workflow result for {name}')
        result = job['result']
        outputs = job.get('outputs', {})
        if not isinstance(outputs, dict):
            raise ValueError(f'invalid workflow outputs for {name}')
        actual = outputs.get('sha')
        if actual not in (None, '') and (not isinstance(actual, str) or not SHA.fullmatch(actual)):
            raise ValueError(f'invalid workflow SHA for {name}')
        actual_attempt = outputs.get('attempt')
        if attempt is not None and actual_attempt is not None and actual_attempt != '':
            if not isinstance(actual_attempt, str) or not re.fullmatch(r'[1-9][0-9]*', actual_attempt):
                raise ValueError(f'invalid workflow attempt for {name}')
        matches = result == 'success' and actual == sha and (attempt is None or actual_attempt == attempt)
        jobs[name] = {'result': result, 'sha': actual, 'status': 'passed' if matches else 'incomplete'}
        if attempt is not None:
            jobs[name]['attempt'] = actual_attempt
    status = 'passed' if all(job['status'] == 'passed' for job in jobs.values()) and not BLOCKERS else 'incomplete'
    return {'sha': sha, 'status': status, 'jobs': jobs, 'blockers': BLOCKERS}


def main():
    try:
        attempt = os.environ['GITHUB_RUN_ATTEMPT'] if os.environ.get('RELEASE_BIND_ATTEMPT') == 'true' else None
        report = evaluate(os.environ['GITHUB_SHA'], json.loads(os.environ['RELEASE_NEEDS'], object_pairs_hook=unique_object), attempt)
    except (KeyError, ValueError) as error:
        report = {'status': 'invalid', 'error': str(error)}
    print(json.dumps(report, indent=2, sort_keys=True))
    return ('passed', 'incomplete', 'invalid').index(report['status'])


if __name__ == '__main__':
    sys.exit(main())
