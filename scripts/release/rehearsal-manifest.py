#!/usr/bin/env python3
"""Bind an unsigned candidate to an independently supplied workflow identity."""
import argparse
import json
import os
import re
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'build-03'))
from lifecycle import digest, pin


def prerelease(value):
    number = r'(?:0|[1-9][0-9]*)'
    identifier = rf'(?:{number}|[0-9]*[A-Za-z-][0-9A-Za-z-]*)'
    if (len(value) > 80 or 'snapshot' in value.lower()
            or not re.fullmatch(rf'{number}\.{number}\.{number}-{identifier}(?:\.{identifier})*', value)):
        raise argparse.ArgumentTypeError('expected a concrete non-SNAPSHOT prerelease without build metadata (max 80 characters)')
    return value


def identity(bundle, version):
    manifest = bundle / 'manifest.json'
    manifest_hash = digest(manifest)
    output = subprocess.check_output([sys.executable, Path(__file__).with_name('bundle-manifest.py'),
                                      'verify', bundle], text=True, timeout=120)
    if output.splitlines() != [version, 'true']:
        raise ValueError(f'expected an Android bundle for {version}')
    if digest(manifest) != manifest_hash:
        raise ValueError('bundle manifest changed during verification')
    core_version, core_commit, _, core_archive_hash = pin()
    return {
        'version': version,
        'repository': os.environ['GITHUB_REPOSITORY'],
        'ref': os.environ['GITHUB_REF'],
        'commit': os.environ['GITHUB_SHA'],
        'run_id': os.environ['GITHUB_RUN_ID'],
        'run_attempt': os.environ['GITHUB_RUN_ATTEMPT'],
        'job': os.environ['GITHUB_JOB'],
        'core': {'version': core_version, 'commit': core_commit, 'archive_sha256': core_archive_hash},
        'bundle_manifest_sha256': manifest_hash,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    commands.add_parser('validate-version').add_argument('version', type=prerelease)
    for command in ('record', 'verify'):
        operation = commands.add_parser(command)
        operation.add_argument('version', type=prerelease)
        operation.add_argument('bundle', type=Path)
        operation.add_argument('record', type=Path)
    args = parser.parse_args()
    if args.command == 'validate-version':
        return

    expected = identity(args.bundle, args.version)
    if args.command == 'record':
        with args.record.open('x') as output:
            output.write(json.dumps(expected, indent=2) + '\n')
    elif json.loads(args.record.read_text()) != expected:
        raise ValueError('bundle or rehearsal identity differs from the original record')
    print(f"Verified candidate manifest SHA-256 {expected['bundle_manifest_sha256']}")


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, KeyError, RuntimeError, subprocess.SubprocessError) as error:
        sys.exit(f'invalid rehearsal: {error}')
