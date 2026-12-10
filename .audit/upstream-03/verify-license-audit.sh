#!/usr/bin/env bash
set -euo pipefail

core_sha=d21484342a1431b018f41e753b328ad049983649
app_sha=4e6c8b3b3a146925aeae9069d4c06d328c2c44a1
license_sha=c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4
core_tree=$(mktemp)
app_tree=$(mktemp)
core_license=$(mktemp)
app_license=$(mktemp)
quickjs_license=$(mktemp)
xim_license=$(mktemp)
trap 'rm -f "$core_tree" "$app_tree" "$core_license" "$app_license" "$quickjs_license" "$xim_license"' EXIT

curl -fsSL "https://api.github.com/repos/herdrdev/herdr-core/git/trees/$core_sha?recursive=1" -o "$core_tree"
curl -fsSL "https://api.github.com/repos/herdrdev/herdr-app/git/trees/$app_sha?recursive=1" -o "$app_tree"
curl -fsSL "https://raw.githubusercontent.com/herdrdev/herdr-core/$core_sha/LICENSE" -o "$core_license"
curl -fsSL "https://raw.githubusercontent.com/herdrdev/herdr-app/$app_sha/LICENSE" -o "$app_license"
curl -fsSL "https://raw.githubusercontent.com/herdrdev/herdr-app/$app_sha/vendor/quickjs-jit-runtime/LICENSE" -o "$quickjs_license"
curl -fsSL "https://raw.githubusercontent.com/herdrdev/herdr-app/$app_sha/vendor/xim-ctext/LICENSE" -o "$xim_license"

for file in "$core_license" "$app_license"; do
  actual=$(sha256sum "$file" | cut -d ' ' -f 1)
  [[ "$actual" == "$license_sha" ]] || { echo "unexpected root LICENSE SHA-256: $actual" >&2; exit 1; }
done
cmp -s "$core_license" "$app_license"
[[ "$(sha256sum "$quickjs_license" | cut -d ' ' -f 1)" == 976ad3d07927343ab99b31510625acba89eac8e0e517c712925620ddeda91b70 ]]
[[ "$(sha256sum "$xim_license" | cut -d ' ' -f 1)" == efa1224931b98468f5005f77285457f8d2eab0a77a15941aa10abbab1ae9a74e ]]

jq -e '[.tree[].path | select(test("(^|/)(LICENSE|NOTICE|COPYING|COPYRIGHT)(\\.|$)|(^|/)THIRD_PARTY"; "i"))] == ["LICENSE"]' "$core_tree" >/dev/null
jq -e '[.tree[].path | select(test("(^|/)(LICENSE|NOTICE|COPYING|COPYRIGHT)(\\.|$)|(^|/)THIRD_PARTY"; "i"))] | sort == ["LICENSE", "vendor/quickjs-jit-runtime/LICENSE", "vendor/xim-ctext/LICENSE", "vendor/zed-xim/LICENSE"]' "$app_tree" >/dev/null

printf 'PASS pinned root LICENSE files match SHA-256 %s\n' "$license_sha"
printf 'PASS Core tree contains no other license, NOTICE, or third-party notice paths\n'
printf 'PASS App tree contains only its root license and three inventoried vendor licenses\n'
printf 'PASS pinned App vendor license files match recorded MIT license hashes\n'
