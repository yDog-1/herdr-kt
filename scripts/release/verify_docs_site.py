#!/usr/bin/env python3
"""Check local links in a generated HTML site without accessing the network."""

import argparse
import sys
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import unquote, urlsplit


class Page(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.links = []
        self.ids = set()

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if "id" in attrs:
            self.ids.add(attrs["id"])
        if tag == "a" and "name" in attrs:
            self.ids.add(attrs["name"])
        for attribute in ("href", "src"):
            if attrs.get(attribute):
                self.links.append(attrs[attribute])


def verify(root, required):
    root = root.resolve()
    errors = []
    for name in required:
        target = (root / name).resolve()
        if not target.is_relative_to(root) or not target.is_file():
            errors.append(f"missing required page: {name}")
    if not (root / "index.html").is_file():
        return errors + ["missing index.html"]
    pages = {}
    for path in root.rglob("*.html"):
        parser = Page()
        parser.feed(path.read_text(encoding="utf-8"))
        pages[path] = parser
    for path, page in pages.items():
        for link in page.links:
            url = urlsplit(link)
            if url.scheme or url.netloc or link.startswith("//"):
                continue
            target = (path.parent / unquote(url.path)).resolve() if url.path else path
            if not target.is_relative_to(root):
                errors.append(f"{path.relative_to(root)}: link escapes site: {link}")
                continue
            if target.is_dir():
                target /= "index.html"
            if not target.is_file():
                errors.append(f"{path.relative_to(root)}: missing target: {link}")
            elif url.fragment and target in pages:
                ids = pages[target].ids
                if url.fragment not in ids and unquote(url.fragment) not in ids:
                    errors.append(f"{path.relative_to(root)}: missing fragment: {link}")
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("site", type=Path)
    parser.add_argument("--require", action="append", default=[], metavar="PAGE")
    args = parser.parse_args()
    errors = verify(args.site, args.require)
    if errors:
        print("\n".join(errors), file=sys.stderr)
        return 1
    print(f"Local HTML links verified: {args.site}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
