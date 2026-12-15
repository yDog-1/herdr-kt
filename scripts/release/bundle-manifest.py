#!/usr/bin/env python3
import hashlib
import json
import pathlib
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


try:
    if sys.argv[1] == 'write':
        manifest.write_text(json.dumps({'version': sys.argv[3], 'android': sys.argv[4], 'files': files()}, indent=2) + '\n')
    else:
        data = json.loads(manifest.read_text())
        if data['files'] != files() or not any(p.startswith('repository/') for p in data['files']):
            raise ValueError('bundle files do not match manifest')
        print(data['version'])
        print(data['android'])
except (OSError, ValueError, KeyError, TypeError) as error:
    sys.exit(f'invalid bundle: {error}')
