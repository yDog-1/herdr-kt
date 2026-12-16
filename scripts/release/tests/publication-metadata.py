#!/usr/bin/env python3
"""Check every publication in a local Maven candidate repository."""
import posixpath
import sys
import xml.etree.ElementTree as ET
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import unquote, urlsplit
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[3]
STYLESHEET = 'styles/reference.css'
METADATA = {'META-INF/MANIFEST.MF', 'META-INF/LICENSE', 'META-INF/NOTICE', 'herdr-kt/package-list'}
CONTENT_TAGS = set('html head title body nav main h1 h2 h3 h4 h5 h6 div span a wbr p '
                   'button code pre u em strong b i ul ol li dl dt dd table tbody thead tr th td '
                   'blockquote br hr s del sup sub'.split())


class ReferencePage(HTMLParser):
    def __init__(self, name):
        super().__init__()
        self.name = name
        self.stylesheets = []
        self.links = set()
        self.headings = 0

    def handle_starttag(self, tag, attrs):
        attributes = dict(attrs)
        assert len(attributes) == len(attrs), f'{self.name}: duplicate attributes'
        for key in attributes:
            assert (key in {'id', 'class', 'lang', 'href', 'rel', 'charset', 'name', 'content',
                            'pageids', 'pointing-to', 'anchor-label', 'tabs-section', 'colspan', 'rowspan'}
                    or key.startswith(('data-', 'aria-'))), f'{self.name}: unexpected attribute {key}'
        if tag == 'meta':
            assert attributes == {'charset': 'utf-8'} or attributes == {
                'name': 'viewport', 'content': 'width=device-width, initial-scale=1'
            }, f'{self.name}: unexpected metadata {attributes}'
        elif tag == 'link':
            expected = posixpath.relpath(STYLESHEET, posixpath.dirname(self.name) or '.')
            assert attributes == {'rel': 'stylesheet', 'href': expected}, (
                f'{self.name}: unexpected resource {attributes}'
            )
            self.stylesheets.append(expected)
        else:
            assert tag in CONTENT_TAGS, f'{self.name}: unexpected element <{tag}>'
            if tag == 'h1':
                self.headings += 1
            if 'href' in attributes:
                href = attributes['href']
                assert tag == 'a' and href and '\\' not in href, f'{self.name}: invalid link {href!r}'
                url = urlsplit(href)
                if url.scheme:
                    assert url.scheme == 'https' and url.hostname, f'{self.name}: invalid link {href!r}'
                else:
                    assert not url.netloc and not url.path.startswith('/'), f'{self.name}: invalid link {href!r}'
                    target = posixpath.join(posixpath.dirname(self.name), unquote(url.path)) if url.path else self.name
                    self.links.add(posixpath.normpath(target))


def check_reference(jar, archive):
    names = set(jar.namelist())
    assert len(names) == len(jar.namelist()), f'{archive}: duplicate entries'
    pages = {name for name in names if name == 'index.html'
             or (name.startswith('herdr-kt/') and name.endswith('.html'))}
    unexpected = {name for name in names if not name.endswith('/')} - pages - METADATA - {STYLESHEET}
    assert not unexpected, f'{archive}: unexpected documentation assets: {", ".join(sorted(unexpected))}'
    assert 'index.html' in pages and len(pages) > 1, f'{archive}: missing API reference pages'
    stylesheet = ROOT / 'gradle' / 'api-docs' / Path(STYLESHEET).name
    assert jar.read(STYLESHEET) == stylesheet.read_bytes(), f'{archive}: unexpected stylesheet bytes'
    edges = {}
    for name in sorted(pages):
        page = ReferencePage(name)
        page.feed(jar.read(name).decode('utf-8'))
        page.close()
        assert page.headings and len(page.stylesheets) == 1, f'{archive}: incomplete page {name}'
        assert page.links <= pages, f'{archive}: {name}: missing local targets {sorted(page.links - pages)}'
        edges[name] = page.links
    reached = set()
    todo = ['index.html']
    while todo:
        name = todo.pop()
        if name not in reached:
            reached.add(name)
            todo.extend(edges[name] - reached)
    assert reached == pages, f'{archive}: unreachable pages {sorted(pages - reached)}'
    print(f'OK {archive}: {len(pages)} navigable HTML pages, no bundled frontend assets')


def check_notices(archive):
    with ZipFile(archive) as package:
        for name in ('LICENSE', 'NOTICE'):
            entry = name if archive.suffix == '.aar' else f'META-INF/{name}'
            assert package.namelist().count(entry) == 1, f'{archive}: expected exactly one {entry}'
            assert package.read(entry) == (ROOT / name).read_bytes(), f'{archive}: incorrect {entry}'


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
    packaging = root.findtext('m:packaging', default='jar', namespaces=ns)
    assert packaging in ('jar', 'aar'), f'{pom}: unexpected packaging {packaging}'
    check_notices(pom.with_suffix(f'.{packaging}'))
    stem = pom.name[:-4]
    for classifier in ('sources', 'javadoc'):
        archive = pom.with_name(f'{stem}-{classifier}.jar')
        assert archive.is_file(), f'{pom}: missing {archive.name}'
        check_notices(archive)
        with ZipFile(archive) as jar:
            names = jar.namelist()
            assert any(not name.endswith('/') and not name.startswith('META-INF/') for name in names), archive
            if classifier == 'javadoc':
                assert any(name.endswith('.html') and jar.getinfo(name).file_size > 0 for name in names), archive
                check_reference(jar, archive)
    print(f'OK {pom}')
