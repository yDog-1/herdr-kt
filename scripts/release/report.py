#!/usr/bin/env python3
"""Aggregate trusted workflow job results without inferring release completeness."""
import json
import os
import sys

REQUIRED = ('build', 'jvm_core', 'ssh_e2e', 'distribution', 'android')
BLOCKERS = {
    'official_inventory_review': 'Complete classification and individual exclusion rationales still require release review.',
    'wire_coverage_review': 'Full frame, event, capability and channel coverage still requires release review.',
    'typed_contracts': 'All parameter and result contract and real-server cases have not been established.',
    'compatibility_reliability_security': 'Full supported-environment, reliability and security acceptance remains unverified.',
    'documentation': 'Full KDoc and published API reference remain incomplete.',
    'upstream_regeneration': 'Upstream regeneration and supported-version regression acceptance remain unverified.',
    'development_evidence': 'Complete per-change Red and Green evidence has not been audited.',
}


def evaluate(sha, needs, required, blockers):
    jobs = {}
    for name in required:
        job = needs.get(name) or {}
        result = job.get('result', 'missing')
        actual_sha = (job.get('outputs') or {}).get('sha')
        passed = bool(sha) and result == 'success' and actual_sha == sha
        jobs[name] = {'result': result, 'sha': actual_sha, 'status': 'passed' if passed else 'incomplete'}
    return {'sha': sha, 'status': 'passed' if jobs and all(j['status'] == 'passed' for j in jobs.values()) and not blockers else 'incomplete',
            'jobs': jobs, 'blockers': blockers}


def main():
    try:
        needs = json.loads(os.environ['RELEASE_NEEDS'])
        if not isinstance(needs, dict):
            raise ValueError('needs must be an object')
        report = evaluate(os.environ['GITHUB_SHA'], needs, REQUIRED, BLOCKERS)
        print(json.dumps(report, indent=2, sort_keys=True))
        return 0 if report['status'] == 'passed' else 1
    except (KeyError, ValueError, TypeError, AttributeError) as error:
        print(json.dumps({'status': 'incomplete', 'error': str(error)}))
        return 1


if __name__ == '__main__':
    sys.exit(main())
