#!/usr/bin/env python3
"""Check the actual Android-enabled release repository's distributable archives."""
import sys
import zipfile
from pathlib import Path

root = Path(__file__).resolve().parents[3]
repository = Path(sys.argv[1]) / 'repository' / 'jp/ydog/herdr-kt'
expected = {name: (root / name).read_bytes() for name in ('LICENSE', 'NOTICE')}
errors = []
for artifact in ('herdr-kt', 'herdr-kt-jvm', 'herdr-kt-android'):
    versions = [path for path in (repository / artifact).glob('*') if path.is_dir()]
    if len(versions) != 1 or not versions[0].is_dir():
        errors.append(f'{artifact}: expected one version directory')
        continue
    directory = versions[0]
    for suffix in ('.aar' if artifact.endswith('-android') else '.jar', '-sources.jar', '-javadoc.jar'):
        path = directory / f'{artifact}-{directory.name}{suffix}'
        try:
            with zipfile.ZipFile(path) as archive:
                prefix = '' if suffix == '.aar' else 'META-INF/'
                corrupt = archive.testzip()
                if corrupt:
                    errors.append(f'{path.name}: corrupt entry {corrupt}')
                names = archive.namelist()
                if len(names) != len(set(names)):
                    errors.append(f'{path.name}: duplicate archive entries')
                for name, data in expected.items():
                    entry = prefix + name
                    if archive.namelist().count(entry) != 1 or archive.read(entry) != data:
                        errors.append(f'{path.name}: missing, duplicate, or incorrect {entry}')
                print(f'{path.name}: checked {prefix}{{LICENSE,NOTICE}}')
        except (OSError, KeyError, zipfile.BadZipFile) as exc:
            errors.append(f'{path.name}: {exc}')
if errors:
    print('\n'.join(errors), file=sys.stderr)
    sys.exit(1)
