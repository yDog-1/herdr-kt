#!/usr/bin/env python3
"""Build and check the local API reference and required release guides."""

import argparse
import os
import re
import subprocess
import sys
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


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--offline", action="store_true", help="run Gradle with cached dependencies only")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    wrapper = "gradlew.bat" if os.name == "nt" else "gradlew"
    build = [str(root / wrapper), "dokkaGeneratePublicationHtml", "--no-daemon", "--rerun-tasks"]
    if args.offline:
        build.append("--offline")
    result = subprocess.run(build, cwd=root)
    if result.returncode:
        return result.returncode
    check_site = [sys.executable, "scripts/release/verify_docs_site.py", "build/dokka/html"]
    for page in REQUIRED_PAGES:
        check_site.extend(("--require", page))
    result = subprocess.run(check_site, cwd=root)
    if result.returncode:
        return result.returncode
    if errors := verify_guides(root, GUIDES):
        print("\n".join(errors), file=sys.stderr)
        return 1
    print("Required release documents and local Markdown links verified")
    return 0


if __name__ == "__main__":
    sys.exit(main())
