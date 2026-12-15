#!/usr/bin/env python3
import hashlib
import json
import pathlib
import re
import sys

bundle = pathlib.Path(sys.argv[2])
manifest = bundle / 'manifest.json'


def files():
    result = {}
    for path in sorted(bundle.rglob('*')):
        if path.is_symlink() or not (path.is_file() or path.is_dir()):
            raise ValueError(f'unsupported bundle entry: {path}')
        if path.is_file() and path != manifest:
            result[path.relative_to(bundle).as_posix()] = hashlib.sha256(path.read_bytes()).hexdigest()
    return result


def validate(version, android, entries):
    semver = r'(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(?:-((?:0|[1-9][0-9]*|[0-9A-Za-z-]*[A-Za-z-][0-9A-Za-z-]*)(?:\.(?:0|[1-9][0-9]*|[0-9A-Za-z-]*[A-Za-z-][0-9A-Za-z-]*))*))?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?'
    if not isinstance(version, str) or not re.fullmatch(semver, version) or 'snapshot' in version.lower():
        raise ValueError('a concrete non-SNAPSHOT SemVer is required')
    if android not in ('true', 'false'):
        raise ValueError('android must be true or false')
    artifacts = {'herdr-kt': ('pom', 'module', 'jar'), 'herdr-kt-jvm': ('pom', 'module', 'jar')}
    if android == 'true':
        artifacts['herdr-kt-android'] = ('pom', 'module', 'aar')
    required = {
        f'repository/jp/ydog/herdr-kt/{artifact}/{version}/{artifact}-{version}.{ext}'
        for artifact, extensions in artifacts.items() for ext in extensions
    }
    if not required.issubset(entries):
        raise ValueError('required publication files are missing')
    android_prefix = 'repository/jp/ydog/herdr-kt/herdr-kt-android/'
    if android == 'false' and any(path.startswith(android_prefix) for path in entries):
        raise ValueError('android publication contradicts manifest')


try:
    if sys.argv[1] == 'write':
        version, android = sys.argv[3:5]
        entries = files()
        validate(version, android, entries)
        manifest.write_text(json.dumps({'version': version, 'android': android, 'files': entries}, indent=2) + '\n')
    else:
        data = json.loads(manifest.read_text())
        entries = files()
        if data['files'] != entries:
            raise ValueError('bundle files do not match manifest')
        validate(data['version'], data['android'], entries)
        print(data['version'])
        print(data['android'])
except (OSError, ValueError, KeyError, TypeError) as error:
    sys.exit(f'invalid bundle: {error}')
