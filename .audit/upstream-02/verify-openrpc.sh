#!/usr/bin/env bash
set -euo pipefail
umask 077

repo=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)
lock="$repo/upstream.lock"
schema="$repo/schema/hc.openrpc.json"
root=$(mktemp -d)
started=0
cleanup() {
  if [[ "$started" == 1 ]]; then
    timeout --foreground --kill-after=5s 10s "$root/herdr-core" server stop >/dev/null 2>&1 || true
    if ! python3 "$repo/.audit/upstream-02/stop-isolated-core.py" "$root/herdr-core" "$HC_SESSION"; then
      echo "isolated Core cleanup failed; preserving $root" >&2
      return 1
    fi
  fi
  rm -rf -- "$root"
}
trap cleanup EXIT
mkdir -p "$root/run" "$root/state" "$root/config" "$root/home"

expected_schema_sha=$(awk -F ': ' '/^    sha256: / { print $2; exit }' "$lock")
source_url=$(awk -F ': ' '/^    source: / { print $2; exit }' "$lock")
actual_schema_sha=$(sha256sum "$schema" | cut -d' ' -f1)
[[ "$actual_schema_sha" == "$expected_schema_sha" ]] || { echo "committed schema SHA mismatch" >&2; exit 1; }

curl --connect-timeout 15 --max-time 120 -fsSL https://releases.herdr.dev/core/0.1.23/manifest.json -o "$root/manifest.json"
manifest_sha=$(awk -F ': ' '/^    official_distribution_manifest_sha256: / { print $2; exit }' "$lock")
[[ "$(sha256sum "$root/manifest.json" | cut -d' ' -f1)" == "$manifest_sha" ]] || { echo "official manifest SHA mismatch" >&2; exit 1; }
readarray -t asset < <(python3 - "$root/manifest.json" <<'PY'
import json, sys
manifest = json.load(open(sys.argv[1]))
if manifest.get("version") != "0.1.23": raise SystemExit("manifest version mismatch")
item = manifest["targets"]["linux-x86_64"]
print(item["url"])
print(item["sha256"])
PY
)
curl --connect-timeout 15 --max-time 120 -fsSL "${asset[0]}" -o "$root/core.tar.gz"
[[ "$(sha256sum "$root/core.tar.gz" | cut -d' ' -f1)" == "${asset[1]}" ]] || { echo "official binary archive SHA mismatch" >&2; exit 1; }
tar -xzf "$root/core.tar.gz" -C "$root"
unset HC_SOCKET
export HC_SESSION="upstream02-$$"
export XDG_RUNTIME_DIR="$root/run" XDG_STATE_HOME="$root/state" XDG_CONFIG_HOME="$root/config" HOME="$root/home"
[[ "$(timeout --foreground --kill-after=5s 15s "$root/herdr-core" --version)" == 'hc 0.1.23' ]] || { echo "unexpected hc version" >&2; exit 1; }
timeout --foreground --kill-after=5s 30s "$root/herdr-core" schema > "$root/binary-schema.json"
started=1
timeout --foreground --kill-after=5s 15s "$root/herdr-core" server start >/dev/null
printf '%s\n' \
  '{"jsonrpc":"2.0","id":81,"method":"rpc.discover","params":{}}' \
  '{"jsonrpc":"2.0","id":82,"method":"hello","params":{}}' \
  | timeout --foreground --kill-after=5s 60s "$root/herdr-core" connect > "$root/responses.jsonl"
python3 - "$schema" "$root/binary-schema.json" "$root/responses.jsonl" "$expected_schema_sha" "$source_url" <<'PY'
import json, sys
from pathlib import Path

committed = json.loads(Path(sys.argv[1]).read_text())
binary = json.loads(Path(sys.argv[2]).read_text())
responses = [json.loads(line) for line in Path(sys.argv[3]).read_text().splitlines() if line]

def require(condition, message):
    if not condition: raise SystemExit(message)

def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False)

require(canonical(committed) == canonical(binary), "hc schema differs semantically from committed OpenRPC")
by_id = {item.get("id"): item for item in responses}
require(set(by_id) == {81, 82}, "missing or unexpected RPC responses")
discover = by_id[81]
hello = by_id[82]
require("error" not in discover and isinstance(discover.get("result"), dict), "rpc.discover failed")
require("error" not in hello and isinstance(hello.get("result"), dict), "hello failed")
require(canonical(discover["result"]) == canonical(committed), "rpc.discover differs semantically from committed OpenRPC")
schema_methods = [method["name"] for method in committed.get("methods", [])]
hello_methods = hello["result"].get("methods")
require(isinstance(hello_methods, list), "hello.methods is missing")
require(len(schema_methods) == len(set(schema_methods)), "schema has duplicate method names")
require(len(hello_methods) == len(set(hello_methods)), "hello.methods has duplicate names")
require(set(hello_methods) == set(schema_methods), "hello.methods does not match OpenRPC methods")
print(f"PASS semantic hc schema and rpc.discover match pinned OpenRPC ({sys.argv[4]})")
print(f"PASS hello.methods matches all {len(schema_methods)} OpenRPC methods")
print(f"Source: {sys.argv[5]}")
PY
timeout --foreground --kill-after=5s 10s "$root/herdr-core" server stop >/dev/null
started=0
printf 'PASS official hc 0.1.23 binary; manifest and archive checksums verified\n'
