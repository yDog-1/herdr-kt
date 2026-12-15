#!/usr/bin/env python3
"""Report upstream changes without executing upstream code or changing pins."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import sys
import yaml
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from rpc_codegen import UniqueKeyLoader

COMPARATOR = Path(__file__).with_name('contract_diff.py')
SHA = re.compile(r'[0-9a-f]{40}')
SEMVER = re.compile(r'v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)')


def lock_value(lock, section, key, nested=None):
    try:
        value = lock[section]
        if nested:
            value = value[nested]
        value = value[key]
    except (KeyError, TypeError):
        raise ValueError(f'missing lock value {section}.{nested or key}.{key}' if nested else f'missing lock value {section}.{key}') from None
    if not isinstance(value, str) or not value:
        raise ValueError(f'invalid lock value {section}.{key}')
    return value


def source_path(url, repo, commit):
    prefix = repo.rstrip('/') + '/blob/' + commit + '/'
    if not url.startswith(prefix):
        raise ValueError(f'source URL must identify pinned repository and commit: {url}')
    path = url[len(prefix):]
    if not path or any(part in ('', '.', '..') for part in path.split('/')) or any(c in path for c in '?#\\'):
        raise ValueError(f'invalid source path: {path}')
    return path


def verify_blob(repo, commit, path, expected, name):
    if not re.fullmatch(r'[0-9a-f]{64}', expected):
        raise ValueError(f'invalid {name} SHA-256')
    blob = git(repo, 'show', commit + ':' + path)
    if hashlib.sha256(blob).hexdigest() != expected:
        raise ValueError(f'{name} pinned hash mismatch')
    return blob


def git(repo, *args):
    proc = subprocess.run(['git', '-C', str(repo), *args], stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=120)
    return proc.stdout


def sha(repo, ref):
    value = git(repo, 'rev-parse', '--verify', ref + '^{commit}').decode().strip()
    if not SHA.fullmatch(value):
        raise ValueError('expected a full SHA-1 commit')
    return value


def clone(url, target):
    if not (url.startswith('https://') or os.path.isabs(url)):
        raise ValueError('repository must be an https URL or absolute local path')
    subprocess.run(['git', 'clone', '--quiet', '--bare', '--no-local', '--', url, str(target)], check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=120)


def paths(repo, old, new):
    return sorted(p.decode('utf-8', 'surrogateescape') for p in git(repo, 'diff', '--no-ext-diff', '--name-only', '-z', '--no-renames', old, new).split(b'\0') if p)


def run(lock, tmp):
    text = yaml.load(lock.read_text(encoding='utf-8'), Loader=UniqueKeyLoader)
    if not isinstance(text, dict):
        raise ValueError('lock must be a mapping')
    core_url = lock_value(text, 'core', 'repository')
    app_url = lock_value(text, 'herdr_app', 'repository')
    core_pin = lock_value(text, 'core', 'commit')
    app_pin = lock_value(text, 'herdr_app', 'commit')
    pin_tag = lock_value(text, 'core', 'tag')
    app_tag = lock_value(text, 'herdr_app', 'tag')
    if not SHA.fullmatch(core_pin) or not SHA.fullmatch(app_pin) or not SEMVER.fullmatch(pin_tag) or not SEMVER.fullmatch(app_tag):
        raise ValueError('invalid pinned SHA or tag')
    core, app = tmp / 'core.git', tmp / 'app.git'
    clone(core_url, core)
    clone(app_url, app)
    if sha(core, core_pin) != core_pin or sha(app, app_pin) != app_pin:
        raise ValueError('pin did not resolve')
    tags = []
    for tag in git(core, 'for-each-ref', '--format=%(refname:strip=2)', 'refs/tags').decode().splitlines():
        match = SEMVER.fullmatch(tag)
        if match:
            tags.append((tuple(map(int, match.groups())), tag))
    if not tags:
        raise ValueError('no strict stable Core tags')
    if sha(core, 'refs/tags/' + pin_tag) != core_pin:
        raise ValueError('pinned Core tag moved')
    if sha(app, 'refs/tags/' + app_tag) != app_pin:
        raise ValueError('pinned App tag moved')
    minimum = source_path(lock_value(text, 'herdr_app', 'core_minimum_source'), app_url, app_pin)
    git(app, 'show', app_pin + ':' + minimum)
    app_source = source_path(lock_value(text, 'herdr_app', 'hc_source'), app_url, app_pin)
    verify_blob(app, app_pin, app_source, lock_value(text, 'herdr_app', 'hc_source_sha256'), 'App hc source')
    verify_blob(app, app_pin, 'Cargo.toml', lock_value(text, 'herdr_app', 'cargo_toml_sha256'), 'App Cargo.toml')
    tag = max(tags)[1]
    candidate = sha(core, 'refs/tags/' + tag)
    core_head = sha(core, 'HEAD')
    app_head = sha(app, 'HEAD')
    documents = {}
    for name, nested in [('schema', 'schema'), ('wire', 'wire_spec')]:
        path = lock_value(text, 'core', 'path', nested)
        if path.startswith('/') or any(part in ('', '.', '..') for part in path.split('/')):
            raise ValueError(f'invalid Core {name} path')
        for label, ref in [('pinned', core_pin), ('stable', candidate)]:
            blob = (verify_blob(core, ref, path, lock_value(text, 'core', 'sha256', nested), name)
                    if label == 'pinned' else git(core, 'show', ref + ':' + path))
            dest = tmp / (label + '-' + name)
            dest.write_bytes(blob)
            documents[label, name] = dest

    def delta(label, ref, tag_changed=False):
        comparison = subprocess.run(
            [sys.executable, str(COMPARATOR), *map(str, (documents['pinned', 'schema'], documents[label, 'schema'],
                                                          documents['pinned', 'wire'], documents[label, 'wire']))],
            capture_output=True, text=True, timeout=120)
        if comparison.returncode not in (0, 1):
            raise ValueError('contract comparator failed: ' + comparison.stderr.strip())
        return {'status': 'changed' if ref != core_pin or tag_changed or comparison.returncode else 'unchanged',
                'review_paths': paths(core, core_pin, ref),
                'contract_status': 'changed' if comparison.returncode else 'unchanged',
                'contract_diff': comparison.stdout}

    stable_delta = delta('stable', candidate, tag != pin_tag)
    head_delta = {'status': 'changed' if core_head != core_pin else 'unchanged',
                  'review_paths': paths(core, core_pin, core_head)}
    app_paths = paths(app, app_pin, app_head)
    changed = stable_delta['status'] == 'changed' or head_delta['status'] == 'changed' or app_head != app_pin
    return {'status': 'changed' if changed else 'unchanged',
            'core': {'pin': {'tag': pin_tag, 'sha': core_pin}, 'head': {'sha': core_head},
                     'stable': {'tag': tag, 'sha': candidate}, 'head_delta': head_delta, 'stable_delta': stable_delta,
                     'pinned_tag': pin_tag, 'pinned_sha': core_pin, 'candidate_tag': tag, 'candidate_sha': candidate,
                     'review_paths': stable_delta['review_paths']},
            'app': {'pinned_sha': app_pin, 'candidate_sha': app_head, 'review_paths': app_paths},
            'contract_status': stable_delta['contract_status'], 'contract_diff': stable_delta['contract_diff']}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--lock', type=Path, default=Path(__file__).resolve().parents[2] / 'upstream.lock')
    args = parser.parse_args()
    try:
        with tempfile.TemporaryDirectory(prefix='upstream-detect-') as directory:
            for key in list(os.environ):
                if key.startswith('GIT_'):
                    del os.environ[key]
            os.environ.update({'GIT_ALLOW_PROTOCOL': 'https:file', 'GIT_TERMINAL_PROMPT': '0', 'GIT_CONFIG_NOSYSTEM': '1', 'GIT_CONFIG_GLOBAL': '/dev/null', 'HOME': directory})
            result = run(args.lock, Path(directory))
        print(json.dumps(result, indent=2))
        return 1 if result['status'] == 'changed' else 0
    except (ValueError, OSError, UnicodeError, yaml.YAMLError, subprocess.SubprocessError, RecursionError) as error:
        detail = error.stderr.decode(errors='replace').strip() if isinstance(error, subprocess.CalledProcessError) and isinstance(error.stderr, bytes) else ''
        print(json.dumps({'status': 'failed', 'error': f'{error}: {detail}' if detail else str(error)}))
        return 2

if __name__ == '__main__':
    raise SystemExit(main())
