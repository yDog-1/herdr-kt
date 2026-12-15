import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).with_name('notify.py')
PIN, HEAD, STABLE = 'a' * 40, 'b' * 40, 'c' * 40
HEAD_MARK = f'<!-- herdr-core-monitor:v1:head:v1.0.0:{PIN}:{HEAD} -->'
STABLE_MARK = f'<!-- herdr-core-monitor:v1:stable:v1.0.0:{PIN}:v1.1.0:{STABLE} -->'


def report():
    def delta(status):
        return {'status': status, 'review_paths': ['SECRET/PATH'],
                'contract_status': 'changed', 'contract_diff': 'SECRET DIFF'}
    return {'status': 'changed', 'core': {'pin': {'tag': 'v1.0.0', 'sha': PIN},
            'head': {'sha': HEAD}, 'stable': {'tag': 'v1.1.0', 'sha': STABLE},
            'head_delta': delta('changed'), 'stable_delta': delta('changed')}}


def project(data):
    core = data['core']
    return {'status': data['status'], 'core': {**{k: core[k] for k in ('pin', 'head', 'stable')},
            'head_delta': {'status': core['head_delta']['status']},
            'stable_delta': {'status': core['stable_delta']['status']}}}


def issue(body, login='github-actions[bot]', kind='Bot', **extra):
    return {'state': 'closed', 'user': {'login': login, 'type': kind}, 'body': body, **extra}


class NotifyTest(unittest.TestCase):
    def test_projection_contains_no_upstream_text_and_is_validated(self):
        result = subprocess.run([sys.executable, str(SCRIPT), '--project'], input=json.dumps(report()),
                                text=True, capture_output=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout), project(report()))
        self.assertNotIn('SECRET', result.stdout)
        data = report()
        data['core']['head']['sha'] = 'bad'
        result = subprocess.run([sys.executable, str(SCRIPT), '--project'], input=json.dumps(data),
                                text=True, capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, '')

    def invoke(self, data, pages=None, fail=False, repo='yDog-1/herdr-kt'):
        with tempfile.TemporaryDirectory() as d:
            path = Path(d)
            (path / 'gh').write_text('''#!/usr/bin/env python3
import json, os, sys
from pathlib import Path
root = Path(os.environ['FAKE_ROOT'])
args = sys.argv[1:]
with (root / 'calls').open('a') as f: f.write(json.dumps(args) + '\\n')
if os.environ.get('FAIL'): sys.exit(1)
if '--input' in args:
    with (root / 'posts').open('a') as f: f.write(sys.stdin.read() + '\\n')
    print('{"number": 17}')
else:
    page = next(x.split('=', 1)[1] for x in args if x.startswith('page='))
    print(json.dumps(json.loads((root / 'pages').read_text()).get(page, [])))
''')
            (path / 'gh').chmod(0o755)
            (path / 'pages').write_text(json.dumps(pages or {}))
            env = dict(os.environ, PATH=str(path) + os.pathsep + os.environ['PATH'], FAKE_ROOT=d, GITHUB_RUN_ID='123')
            if fail:
                env['FAIL'] = '1'
            result = subprocess.run([sys.executable, str(SCRIPT), '--repo', repo],
                                    input=json.dumps(project(data)), text=True, capture_output=True, env=env)
            calls = [json.loads(x) for x in (path / 'calls').read_text().splitlines()] if (path / 'calls').exists() else []
            posts = [json.loads(x) for x in (path / 'posts').read_text().splitlines()] if (path / 'posts').exists() else []
            return result, calls, posts

    def test_changed_creates_separate_issues_without_raw_data(self):
        result, calls, posts = self.invoke(report())
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(posts), 2)
        bodies = [p['body'] for p in posts]
        self.assertTrue(any(HEAD_MARK in b for b in bodies))
        self.assertTrue(any(STABLE_MARK in b for b in bodies))
        self.assertNotIn('SECRET', json.dumps(posts))
        for body in bodies:
            self.assertIn('@yDog-1', body)
            self.assertIn('https://github.com/yDog-1/herdr-kt/actions/runs/123', body)
            self.assertIn(PIN, body)
            self.assertIn('v1.0.0', body)
        head_body = next(b for b in bodies if HEAD_MARK in b)
        stable_body = next(b for b in bodies if STABLE_MARK in b)
        self.assertIn(f'https://github.com/herdrdev/herdr-core/compare/{PIN}...{HEAD}', head_body)
        self.assertIn(f'https://github.com/herdrdev/herdr-core/compare/{PIN}...{STABLE}', stable_body)
        self.assertNotIn(STABLE, head_body)
        self.assertNotIn(HEAD, stable_body)
        self.assertTrue(any('--input' in c for c in calls))

    def test_later_page_closed_stable_suppresses_only_stable(self):
        filler = [issue('', login='someone', kind='User')] * 100
        result, calls, posts = self.invoke(report(), {'1': filler, '2': [issue(STABLE_MARK)]})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(posts), 1)
        self.assertIn(HEAD_MARK, posts[0]['body'])
        self.assertTrue(any('page=2' in c for c in calls))

    def test_advance_head_does_not_reannounce_stable(self):
        data = report()
        data['core']['head']['sha'] = 'd' * 40
        result, _, posts = self.invoke(data, {'1': [issue(HEAD_MARK), issue(STABLE_MARK)]})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(posts), 1)
        self.assertIn(':head:', posts[0]['body'])
        self.assertNotIn(STABLE_MARK, posts[0]['body'])

    def test_advance_stable_does_not_reannounce_head(self):
        data = report()
        data['core']['stable'] = {'tag': 'v1.2.0', 'sha': 'e' * 40}
        result, _, posts = self.invoke(data, {'1': [issue(HEAD_MARK), issue(STABLE_MARK)]})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(posts), 1)
        self.assertIn(':stable:', posts[0]['body'])
        self.assertNotIn(HEAD, posts[0]['body'])

    def test_untrusted_or_inexact_markers_do_not_suppress(self):
        for item in [issue(HEAD_MARK, login='other'), issue(HEAD_MARK, kind='User'),
                     issue(HEAD_MARK.replace(' -->', ' extra -->')), issue('prefix ' + HEAD_MARK),
                     issue(HEAD_MARK, pull_request={})]:
            with self.subTest(issue=item):
                result, _, posts = self.invoke(report(), {'1': [item, issue(STABLE_MARK)]})
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(len(posts), 1)
                self.assertIn(HEAD_MARK, posts[0]['body'])

    def test_unchanged_core_skips_github_even_if_app_changed(self):
        data = report()
        data['core']['head_delta']['status'] = 'unchanged'
        data['core']['stable_delta']['status'] = 'unchanged'
        data['core']['head']['sha'] = PIN
        data['core']['stable'] = dict(data['core']['pin'])
        result, calls, posts = self.invoke(data)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(calls, [])
        self.assertEqual(posts, [])

    def test_bad_input_and_page_failure_do_not_post(self):
        data = report()
        data['core']['head']['sha'] = 'bad'
        result, calls, posts = self.invoke(data)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(calls, [])
        self.assertEqual(posts, [])
        result, _, posts = self.invoke(report(), fail=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(posts, [])
        filler = [issue('', login='someone', kind='User')] * 100
        result, _, posts = self.invoke(report(), {'1': filler, '2': {'unexpected': 'response'}})
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(posts, [])

    def test_missing_bot_issue_body_fails_without_posting(self):
        item = issue(None)
        del item['body']
        result, calls, posts = self.invoke(report(), {'1': [item, issue(STABLE_MARK)]})
        self.assertIn('GET', calls[0])
        self.assertEqual(posts, [])
        self.assertEqual(result.returncode, 1, result.stderr)

    def test_null_bot_issue_body_is_accepted(self):
        result, _, posts = self.invoke(report(), {'1': [issue(None), issue(HEAD_MARK), issue(STABLE_MARK)]})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(posts, [])

    def test_deleted_author_does_not_hide_later_bot_issue(self):
        filler = [issue('', login='someone', kind='User')] * 99 + [{'user': None, 'body': HEAD_MARK}]
        result, calls, posts = self.invoke(report(), {'1': filler, '2': [issue(HEAD_MARK), issue(STABLE_MARK)]})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(any('page=2' in call for call in calls))
        self.assertEqual(posts, [])

    def test_contradictory_statuses_fail_before_github(self):
        variants = []
        data = report()
        data['status'] = 'unchanged'
        variants.append(data)
        data = report()
        data['core']['head_delta']['status'] = 'unchanged'
        variants.append(data)
        data = report()
        data['core']['stable_delta']['status'] = 'unchanged'
        variants.append(data)
        data = report()
        data['core']['head']['sha'] = PIN
        variants.append(data)
        data = report()
        data['core']['stable'] = dict(data['core']['pin'])
        variants.append(data)
        for data in variants:
            with self.subTest(data=data):
                result, calls, posts = self.invoke(data)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(calls, [])
                self.assertEqual(posts, [])
                projection = subprocess.run([sys.executable, str(SCRIPT), '--project'],
                                            input=json.dumps(data), text=True, capture_output=True)
                self.assertNotEqual(projection.returncode, 0)
                self.assertEqual(projection.stdout, '')

    def test_noncanonical_repository_is_rejected_before_github(self):
        for repo in ('attacker/repo', 'ydog-1/herdr-kt', 'yDog-1/HERDR-KT'):
            with self.subTest(repo=repo):
                result, calls, posts = self.invoke(report(), repo=repo)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(calls, [])
                self.assertEqual(posts, [])

    def test_open_and_closed_bot_issues_suppress_posts(self):
        result, _, posts = self.invoke(report(), {'1': [issue(HEAD_MARK, state='open'), issue(STABLE_MARK)]})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(posts, [])


if __name__ == '__main__':
    unittest.main()
