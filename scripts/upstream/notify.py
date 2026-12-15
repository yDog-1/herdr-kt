#!/usr/bin/env python3
"""Create separate Core HEAD and stable monitoring issues.

Read detect.py JSON from stdin. Run with --repo OWNER/REPO and a GitHub Actions
credential authorized to read and create issues. The workflow must serialize
runs: GitHub's list-then-create API does not provide an atomic uniqueness check.
"""
import argparse
import json
import os
import re
import subprocess
import sys

SHA = re.compile(r'[0-9a-f]{40}\Z')
REPO = 'yDog-1/herdr-kt'
BOT = 'github-actions[bot]'


def parse_report(data):
    if not isinstance(data, dict) or data.get('status') not in ('changed', 'unchanged'):
        raise ValueError('detector did not produce a successful report')
    core = data['core']
    pin, head, stable = core['pin'], core['head'], core['stable']
    shas = [pin['sha'], head['sha'], stable['sha']]
    if any(not isinstance(sha, str) or not SHA.fullmatch(sha) for sha in shas):
        raise ValueError('invalid Core SHA')
    for item in (pin, stable):
        if not isinstance(item['tag'], str) or not re.fullmatch(r'v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)', item['tag']):
            raise ValueError('invalid Core tag')
    for delta in (core['head_delta'], core['stable_delta']):
        if delta['status'] not in ('changed', 'unchanged'):
            raise ValueError('invalid delta status')
    head_changed = core['head_delta']['status'] == 'changed'
    stable_changed = core['stable_delta']['status'] == 'changed'
    if (head_changed != (head['sha'] != pin['sha'])
            or stable_changed != (stable['tag'] != pin['tag'] or stable['sha'] != pin['sha'])
            or (data['status'] == 'unchanged' and (head_changed or stable_changed))):
        raise ValueError('inconsistent detector status and revisions')
    return {'status': data['status'], 'core': {
        'pin': {'tag': pin['tag'], 'sha': pin['sha']},
        'head': {'sha': head['sha']},
        'stable': {'tag': stable['tag'], 'sha': stable['sha']},
        'head_delta': {'status': core['head_delta']['status']},
        'stable_delta': {'status': core['stable_delta']['status']}}}


def gh(*args, body=None):
    result = subprocess.run(['gh', 'api', *args], input=body, text=True, capture_output=True, check=True, timeout=120)
    return json.loads(result.stdout)


def existing_markers(repo, markers):
    page = 1
    found = set()
    while True:
        issues = gh('--method', 'GET', f'repos/{repo}/issues', '-f', 'state=all', '-f', 'per_page=100', '-f', f'page={page}')
        if not isinstance(issues, list) or len(issues) > 100:
            raise ValueError('invalid issue page')
        for issue in issues:
            if not isinstance(issue, dict) or 'user' not in issue:
                raise ValueError('invalid issue')
            user = issue['user']
            if user is None:
                continue
            if not isinstance(user, dict):
                raise ValueError('invalid issue author')
            if not isinstance(user.get('login'), str) or not isinstance(user.get('type'), str):
                raise ValueError('invalid issue author')
            body = issue.get('body')
            if body is not None and not isinstance(body, str):
                raise ValueError('invalid issue body')
            if 'pull_request' not in issue and user.get('login') == BOT and user.get('type') == 'Bot':
                if 'body' not in issue:
                    raise ValueError('missing issue body')
                found.update(markers.intersection((body or '').splitlines()))
        if len(issues) < 100:
            return found
        page += 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', help='GitHub repository OWNER/REPO')
    parser.add_argument('--project', action='store_true', help='emit a safe detector projection without contacting GitHub')
    args = parser.parse_args()
    try:
        report = parse_report(json.load(sys.stdin))
        if args.project:
            print(json.dumps(report))
            return 0
        if args.repo != REPO:
            raise ValueError('notification is restricted to the canonical repository')
        run_id = os.environ.get('GITHUB_RUN_ID', '')
        if not re.fullmatch(r'[1-9][0-9]*', run_id):
            raise ValueError('invalid GITHUB_RUN_ID')
        core = report['core']
        pin, pin_tag, head, stable = core['pin']['sha'], core['pin']['tag'], core['head']['sha'], core['stable']
        candidates = []
        if core['head_delta']['status'] == 'changed':
            marker = f'<!-- herdr-core-monitor:v1:head:{pin_tag}:{pin}:{head} -->'
            candidates.append((marker, f'Review Herdr Core HEAD {head[:12]}',
                               {'kind': 'head', 'pin_tag': pin_tag, 'pin_sha': pin, 'head_sha': head}))
        if core['stable_delta']['status'] == 'changed':
            marker = f"<!-- herdr-core-monitor:v1:stable:{pin_tag}:{pin}:{stable['tag']}:{stable['sha']} -->"
            candidates.append((marker, f"Review Herdr Core {stable['tag']}",
                               {'kind': 'stable', 'pin_tag': pin_tag, 'pin_sha': pin, 'stable_tag': stable['tag'], 'stable_sha': stable['sha']}))
        if not candidates:
            print('Core unchanged; no issue needed')
            return 0
        found = existing_markers(args.repo, {marker for marker, _, _ in candidates})
        for marker, title, revision in candidates:
            if marker in found:
                continue
            observed = revision.get('head_sha', revision.get('stable_sha'))
            compare = f'https://github.com/herdrdev/herdr-core/compare/{pin}...{observed}'
            run = f'https://github.com/{args.repo}/actions/runs/{run_id}'
            owner = args.repo.split('/')[0]
            body = (marker + f'\n\n@{owner}\n\n```json\n' + json.dumps(revision, indent=2)
                    + f'\n```\n\nCore comparison: {compare}\nWorkflow run: {run}\n')
            payload = json.dumps({'title': title, 'body': body})
            result = gh('--method', 'POST', f'repos/{args.repo}/issues', '--input', '-', body=payload)
            if not isinstance(result, dict) or not isinstance(result.get('number'), int):
                raise ValueError('invalid issue creation response')
            print(f"Created issue #{result['number']}")
        return 0
    except (ValueError, KeyError, TypeError, OSError, subprocess.SubprocessError) as error:
        print(f'notification failed: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
