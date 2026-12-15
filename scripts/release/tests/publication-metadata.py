#!/usr/bin/env python3
"""Check every publication in a local Maven candidate repository."""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile

repo = Path(sys.argv[1])
poms = sorted(repo.rglob('*.pom'))
assert poms, f'No POMs under {repo}'
ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
for pom in poms:
    root = ET.parse(pom).getroot()
    expected = {
        'name': 'herdr-kt',
        'description': 'Unofficial Kotlin SDK for Herdr-core.',
        'url': 'https://github.com/yDog-1/herdr-kt',
        'licenses/license/name': 'Apache License, Version 2.0',
        'licenses/license/url': 'https://www.apache.org/licenses/LICENSE-2.0.txt',
        'scm/url': 'https://github.com/yDog-1/herdr-kt',
        'scm/connection': 'scm:git:https://github.com/yDog-1/herdr-kt.git',
        'scm/developerConnection': 'scm:git:ssh://git@github.com/yDog-1/herdr-kt.git',
        'developers/developer/id': 'yDog-1',
        'developers/developer/name': 'yDog',
        'developers/developer/url': 'https://github.com/yDog-1',
    }
    for path, value in expected.items():
        actual = root.findtext('/'.join('m:' + part for part in path.split('/')), namespaces=ns)
        assert actual == value, f'{pom}: {path}: {actual!r} != {value!r}'
    assert root.find('m:developers/m:developer/m:email', ns) is None
    stem = pom.name[:-4]
    for classifier in ('sources', 'javadoc'):
        archive = pom.with_name(f'{stem}-{classifier}.jar')
        assert archive.is_file(), f'{pom}: missing {archive.name}'
        with ZipFile(archive) as jar:
            names = jar.namelist()
            assert any(not name.endswith('/') and not name.startswith('META-INF/') for name in names), archive
            if classifier == 'javadoc':
                assert any(name.endswith('.html') and jar.getinfo(name).file_size > 0 for name in names), archive
    print(f'OK {pom}')
