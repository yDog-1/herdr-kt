#!/usr/bin/env bash
set -euo pipefail
umask 077

script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
lock="$script_dir/../../upstream.lock"
root=$(mktemp -d)
started=0
cleanup() {
  if [[ "$started" == 1 ]]; then "$root/herdr-core" server stop >/dev/null 2>&1 || true; fi
  rm -rf -- "$root"
}
trap cleanup EXIT
mkdir -p "$root/run" "$root/state" "$root/config" "$root/home"

curl -fsSL https://releases.herdr.dev/core/0.1.23/manifest.json -o "$root/manifest.json"
pinned_manifest_sha=$(awk -F ': ' '/^    official_distribution_manifest_sha256: / { print $2; exit }' "$lock")
actual_manifest_sha=$(sha256sum "$root/manifest.json" | cut -d' ' -f1)
test "$actual_manifest_sha" = "$pinned_manifest_sha"
readarray -t asset < <(python3 - "$root/manifest.json" <<'PY'
import json, sys

def require(condition, message):
    if not condition:
        raise SystemExit(message)

with open(sys.argv[1]) as stream:
    manifest = json.load(stream)
require(manifest.get("version") == "0.1.23", "manifest version is not 0.1.23")
item = manifest["targets"]["linux-x86_64"]
print(item["url"])
print(item["sha256"])
PY
)
curl -fsSL "${asset[0]}" -o "$root/core.tar.gz"
actual=$(sha256sum "$root/core.tar.gz" | cut -d' ' -f1)
test "$actual" = "${asset[1]}"
tar -xzf "$root/core.tar.gz" -C "$root"
test "$("$root/herdr-core" --version)" = 'hc 0.1.23'

export HC_SESSION="upstream01-$$"
export XDG_RUNTIME_DIR="$root/run" XDG_STATE_HOME="$root/state" XDG_CONFIG_HOME="$root/config" HOME="$root/home"
"$root/herdr-core" server start >/dev/null
started=1
printf '%s\n' '{"jsonrpc":"2.0","id":71,"method":"hello","params":{}}' | "$root/herdr-core" connect > "$root/hello-plain.jsonl"
printf '%s\n' '{"jsonrpc":"2.0","id":72,"method":"hello","params":{"framed":true}}' | "$root/herdr-core" connect > "$root/hello-framed.jsonl"
python3 - "$root/hello-plain.jsonl" "$root/hello-framed.jsonl" "$script_dir/app-required-methods.txt" <<'PY'
import json, re, sys
from pathlib import Path

def require(condition, message):
    if not condition:
        raise SystemExit(message)

plain, framed = [json.load(open(path))["result"] for path in sys.argv[1:3]]
script_dir = Path(sys.argv[3]).resolve().parent
source = (script_dir / "app-hc.rs").read_text()
match = re.search(r'pub const USES:.*?= &\[(.*?)\];', source)
require(match is not None, "could not find pinned App USES declaration")
source_methods = re.findall(r'"([^"]+)"', match.group(1))
required = Path(sys.argv[3]).read_text().splitlines()
require(len(source_methods) == len(set(source_methods)), "pinned App USES contains duplicate methods")
require(required == source_methods, "app-required-methods.txt differs from pinned app-hc.rs USES")
require(plain.get("version") == framed.get("version") == "0.1.23", "hello version mismatch")
require(plain.get("generation") == framed.get("generation") == 1, "hello generation mismatch")
require(plain.get("framed") is False and framed.get("framed") is True, "plain/framed mode mismatch")
features = {"automatic_input", "resize_notifications"}
require(features <= set(plain.get("features", [])), "plain hello missing required features")
require(features <= set(framed.get("features", [])), "framed hello missing required features")
require(set(source_methods) <= set(plain.get("methods", [])), "Core hello missing App-required methods")
require(plain.get("core") == framed.get("core"), "plain/framed Core identities differ")
print("Core 0.1.23 generation 1; plain and framed hello pass")
print("Features: automatic_input, resize_notifications")
print(f"Pinned App required methods present: {len(source_methods)}")
PY
"$root/herdr-core" server stop >/dev/null
started=0
printf 'PASS manifest SHA-256 %s\n' "$actual_manifest_sha"
printf 'PASS archive SHA-256 %s\n' "$actual"
