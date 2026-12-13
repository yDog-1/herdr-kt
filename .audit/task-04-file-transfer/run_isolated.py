#!/usr/bin/env python3
"""Run a workload with the pinned official Core without the release download.

`scripts/build-03/lifecycle.py` fetches the release archive and verifies its SHA-256 against
`upstream.lock`. This wrapper replaces only that fetch with the archive already on this machine,
verifying the same SHA-256 before extracting it into the fresh lifecycle root. Everything else stays the
lifecycle's own path: a unique `HC_SESSION=build03-*`, HOME and XDG directories under a new root, a
started server, a deadline-bounded workload in its own PID namespace, `server stop`, and the pidfd exit
check. The extracted `herdr-core` reports `hc 0.1.23` and has SHA-256 `10efdba0...`.
"""

import hashlib
import shutil
import sys
import tarfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "scripts" / "build-03"))

import lifecycle  # noqa: E402

LOCAL_ARCHIVE = Path("/tmp/herdr-core-0.1.23-official.tar.gz")


def pinned_from_local_archive(root: Path, asset_url: str, expected_hash: str) -> Path:
    archive = root / "herdr-core.tar.gz"
    shutil.copyfile(LOCAL_ARCHIVE, archive)
    actual = hashlib.sha256(archive.read_bytes()).hexdigest()
    if actual != expected_hash:
        raise RuntimeError(f"local Core archive SHA-256 mismatch: {actual} != {expected_hash}")
    with tarfile.open(archive, "r:gz") as package:
        members = package.getmembers()
        if any(Path(item.name).is_absolute() or ".." in Path(item.name).parts for item in members):
            raise RuntimeError("unsafe path in official Core archive")
        package.extractall(root, members=members)
    binary = root / "herdr-core"
    if not binary.is_file():
        raise RuntimeError("official Core archive did not contain herdr-core")
    binary.chmod(binary.stat().st_mode | 0o100)
    return binary.resolve()


def main(argv: list[str]) -> int:
    if not argv:
        raise SystemExit("pass lifecycle.py arguments, ending with `--workload-command <command>`")
    lifecycle.download_pinned = pinned_from_local_archive
    return lifecycle.main(argv)


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
