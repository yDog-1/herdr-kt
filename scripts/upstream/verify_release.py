#!/usr/bin/env python3
"""Verify pinned upstream inputs and generated release artifacts without running upstream code."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile

import yaml

from detect import SHA, SEMVER, clone, git, lock_value, sha, source_path, verify_blob
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from rpc_codegen import UniqueKeyLoader

ROOT = Path(__file__).resolve().parents[2]


def command(*args):
    subprocess.run(list(map(str, args)), cwd=ROOT, check=True, timeout=180)


def check_inventory(generated, tracked):
    if generated.read_bytes() != tracked.read_bytes():
        raise ValueError('generated official inventory differs from tracked inventory')


def verify(lock_path, core_source, app_source, inventory):
    lock = yaml.load(lock_path.read_text(encoding='utf-8'), Loader=UniqueKeyLoader)
    if not isinstance(lock, dict):
        raise ValueError('lock must be a mapping')
    with tempfile.TemporaryDirectory(prefix='upstream-release-') as directory:
        tmp = Path(directory)
        for key in list(os.environ):
            if key.startswith('GIT_'):
                del os.environ[key]
        os.environ.update({'GIT_ALLOW_PROTOCOL': 'https:file', 'GIT_TERMINAL_PROMPT': '0',
                           'GIT_CONFIG_NOSYSTEM': '1', 'GIT_CONFIG_GLOBAL': '/dev/null', 'HOME': directory})
        repos = {}
        for section, override in [('core', core_source), ('herdr_app', app_source)]:
            url = lock_value(lock, section, 'repository')
            if url != {'core': 'https://github.com/herdrdev/herdr-core', 'herdr_app': 'https://github.com/herdrdev/herdr-app'}[section]:
                raise ValueError(f'{section} repository is not the official repository')
            commit = lock_value(lock, section, 'commit')
            tag = lock_value(lock, section, 'tag')
            if not SHA.fullmatch(commit) or not SEMVER.fullmatch(tag):
                raise ValueError(f'invalid {section} commit or tag')
            repo = tmp / (section + '.git')
            clone(str(override.resolve()) if override else url, repo)
            if sha(repo, commit) != commit or sha(repo, 'refs/tags/' + tag) != commit:
                raise ValueError(f'{section} tag or commit mismatch')
            tree = tmp / section
            tree.mkdir()
            command('git', '--git-dir', repo, '--work-tree', tree, '-c', 'core.hooksPath=/dev/null', 'checkout', '--force', commit, '--', '.')
            repos[section] = (repo, tree, commit, url)
        core, core_tree, core_pin, _ = repos['core']
        app, app_tree, app_pin, app_url = repos['herdr_app']
        for name in ('schema', 'wire_spec'):
            path = lock_value(lock, 'core', 'path', name)
            if path.startswith('/') or any(p in ('', '.', '..') for p in path.split('/')):
                raise ValueError(f'invalid {name} path')
            blob = verify_blob(core, core_pin, path, lock_value(lock, 'core', 'sha256', name), name)
            if name == 'schema' and blob != (ROOT / 'schema/hc.openrpc.json').read_bytes():
                raise ValueError('tracked schema differs from pinned official source')
        app_path = source_path(lock_value(lock, 'herdr_app', 'hc_source'), app_url, app_pin)
        verify_blob(app, app_pin, app_path, lock_value(lock, 'herdr_app', 'hc_source_sha256'), 'App hc source')
        verify_blob(app, app_pin, 'Cargo.toml', lock_value(lock, 'herdr_app', 'cargo_toml_sha256'), 'App Cargo.toml')
        minimum = source_path(lock_value(lock, 'herdr_app', 'core_minimum_source'), app_url, app_pin)
        git(app, 'show', app_pin + ':' + minimum)
        generated = tmp / 'official-tests.tsv'
        command(sys.executable, 'docs/inventory/generate.py', '--core', core_tree, '--app', app_tree, '--output', generated)
        check_inventory(generated, inventory)
        command(sys.executable, 'scripts/rpc_codegen.py', '--check', '--kotlin-output', 'src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/generated/TemplatesRpc.kt')
        command(sys.executable, '-m', 'unittest', 'scripts.upstream.test_contract_diff', 'scripts.upstream.test_detect', 'scripts.upstream.test_verify_release')
        print('PASS: pinned source provenance, schema, wire, inventory, bindings, comparator and detector')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--lock', type=Path, default=ROOT / 'upstream.lock')
    parser.add_argument('--core-source', type=Path, help='local read-only Git mirror instead of network')
    parser.add_argument('--app-source', type=Path, help='local read-only Git mirror instead of network')
    parser.add_argument('--inventory', type=Path, default=ROOT / 'docs/inventory/official-tests.tsv')
    args = parser.parse_args()
    try:
        verify(args.lock, args.core_source, args.app_source, args.inventory)
    except (ValueError, OSError, UnicodeError, yaml.YAMLError, subprocess.SubprocessError) as error:
        print(f'FAIL: {error}', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
