#!/usr/bin/env python3
"""Build and check the local API reference and required release guides."""

import argparse
import os
import re
import subprocess
import sys
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import unquote, urlsplit

GUIDES = (
    "README.md",
    "LICENSE",
    "NOTICE",
    "CHANGELOG.md",
    "docs/api.md",
    "docs/compatibility.md",
    "scripts/release/consumer/README.md",
)
API = "herdr-kt/jp.ydog.herdr.kt."
REQUIRED_PAGES = (
    API + "session/-herdr-session/index.html",
    API + "transport/-byte-stream-transport/index.html",
    API + "transport/-local-process-transport/index.html",
    API + "transport.ssh/-ssh-exec-transport/index.html",
    API + "events/-events/index.html",
)
GENERATED = API + "rpc.generated/"
REFERENCE = {
    GENERATED + "index.html": ("index.html", "FileReadRpc"),
    GENERATED + "-file-read-rpc/index.html": (GENERATED + "index.html", "Read a text file"),
    GENERATED + "-file-read-rpc/read.html": (GENERATED + "-file-read-rpc/index.html", "Wire name"),
    GENERATED + "-display/index.html": (GENERATED + "index.html", "viewer"),
    GENERATED + "-display/cell.html": (GENERATED + "-display/index.html", "Wire name"),
    GENERATED + "-children/index.html": (GENERATED + "index.html", "Wire values"),
    GENERATED + "-children/-any/index.html": (GENERATED + "-children/index.html", "Wire value"),
    GENERATED + "-optional-nullable/index.html": (GENERATED + "index.html", "Distinguishes"),
    GENERATED + "-optional-nullable/-null/index.html": (GENERATED + "-optional-nullable/index.html", "JSON null"),
    GENERATED + "-hello-rpc/index.html": (GENERATED + "index.html", "Handshake"),
    GENERATED + "-hello-rpc/decode.html": (GENERATED + "-hello-rpc/index.html", "Decodes"),
    GENERATED + "-file-read-result/index.html": (GENERATED + "index.html", "Named JSON properties"),
    GENERATED + "-file-read-result/additional-properties.html": (
        GENERATED + "-file-read-result/index.html", "JSON properties not represented"
    ),
}
INLINE_LINK = re.compile(r"\]\(([^\s)]+)\)")
HEADING = re.compile(r"^ {0,3}#{1,6}\s+(.+?)\s*#*\s*$")
FENCE = re.compile(r"^ {0,3}(`{3,}|~{3,})(.*)$")


def prose_lines(path):
    fence = None
    for line in path.read_text(encoding="utf-8").splitlines():
        if match := FENCE.match(line):
            marker, rest = match.groups()
            if fence is None:
                fence = marker
                continue
            if marker.startswith(fence) and not rest.strip():
                fence = None
                continue
        if fence is None:
            yield line


def headings(path):
    ids = set()
    for line in prose_lines(path):
        if match := HEADING.match(line):
            slug = re.sub(r"[^\w -]", "", match[1].lower()).replace(" ", "-")
            candidate, duplicate = slug, 0
            while candidate in ids:
                duplicate += 1
                candidate = f"{slug}-{duplicate}"
            ids.add(candidate)
    return ids


def verify_guides(root, required):
    root = root.resolve()
    errors = []
    for name in required:
        guide = root / name
        if not guide.is_file() or not guide.read_text(encoding="utf-8").strip():
            errors.append(f"missing or empty required document: {name}")
            continue
        if guide.suffix != ".md":
            continue
        for line in prose_lines(guide):
            for link in INLINE_LINK.findall(line):
                url = urlsplit(link)
                if url.scheme or url.netloc or link.startswith("//"):
                    continue
                target = (guide.parent / unquote(url.path)).resolve() if url.path else guide
                if not target.is_relative_to(root):
                    errors.append(f"{name}: link escapes repository: {link}")
                elif not target.exists():
                    errors.append(f"{name}: missing target: {link}")
                elif target.suffix == ".md" and target.is_file() and url.fragment:
                    if unquote(url.fragment) not in headings(target):
                        errors.append(f"{name}: missing heading: {link}")
    return errors


class ReferencePage(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.links = []
        self.text = []
        self.hidden = 0

    def handle_starttag(self, tag, attrs):
        if tag in ("script", "style"):
            self.hidden += 1
        if tag == "a":
            self.links.append(dict(attrs).get("href", ""))

    def handle_endtag(self, tag):
        if tag in ("script", "style"):
            self.hidden -= 1

    def handle_data(self, data):
        if not self.hidden:
            self.text.append(data)


def verify_reference(root, required=REFERENCE):
    root = root.resolve()
    pages = {}
    errors = []
    for name in sorted({"index.html", *required, *(parent for parent, _ in required.values())}):
        path = root / name
        if not path.is_file():
            errors.append(f"missing required page: {name}")
            continue
        page = ReferencePage()
        page.feed(path.read_text(encoding="utf-8"))
        pages[name] = page
    for name, (parent, expected) in required.items():
        if name in pages and expected not in " ".join(" ".join(pages[name].text).split()):
            errors.append(f"missing reference text: {name}: {expected}")
        if parent in pages and name in pages:
            targets = set()
            for link in pages[parent].links:
                url = urlsplit(link)
                if not url.scheme and not url.netloc and url.path and not link.startswith("//"):
                    target = (root / parent).parent / unquote(url.path)
                    if target.is_dir():
                        target /= "index.html"
                    targets.add(target.resolve())
            if (root / name).resolve() not in targets:
                errors.append(f"missing navigation: {parent} -> {name}")
    return errors


def build_reference(root, offline):
    wrapper = "gradlew.bat" if os.name == "nt" else "gradlew"
    build = [str(root / wrapper), "dokkaGeneratePublicationHtml", "--no-daemon", "--rerun-tasks",
             "-PdocsReportUndocumented=true"]
    if offline:
        build.append("--offline")
    result = subprocess.run(build, cwd=root, capture_output=True, text=True)
    print(result.stdout, end="", flush=True)
    print(result.stderr, end="", file=sys.stderr)
    if result.returncode:
        return result.returncode
    if "Undocumented:" in result.stdout or "Undocumented:" in result.stderr:
        print("Dokka reported undocumented declarations", file=sys.stderr)
        return 1
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--offline", action="store_true", help="run Gradle with cached dependencies only")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    if status := build_reference(root, args.offline):
        return status
    check_site = [sys.executable, "scripts/release/verify_docs_site.py", "build/dokka/html"]
    for page in REQUIRED_PAGES:
        check_site.extend(("--require", page))
    result = subprocess.run(check_site, cwd=root)
    if result.returncode:
        return result.returncode
    if errors := verify_reference(root / "build/dokka/html"):
        print("\n".join(errors), file=sys.stderr)
        return 1
    if errors := verify_guides(root, GUIDES):
        print("\n".join(errors), file=sys.stderr)
        return 1
    print("Required release documents and local Markdown links verified")
    return 0


if __name__ == "__main__":
    sys.exit(main())
