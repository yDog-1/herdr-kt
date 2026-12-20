#!/usr/bin/env bash
set -euo pipefail

script=$(cd "$(dirname "$0")/.." && pwd)/release-tag.sh
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
remote="$tmp/remote"
git init --quiet --object-format=sha1 "$remote"
git -C "$remote" config user.name 'Release test'
git -C "$remote" config user.email release@example.invalid
git -C "$remote" commit --quiet --allow-empty -m first
commit=$(git -C "$remote" rev-parse HEAD)
git -C "$remote" commit --quiet --allow-empty -m second
other=$(git -C "$remote" rev-parse HEAD)
git -C "$remote" tag -am release v0.1.0 "$commit" >/dev/null
object=$(git -C "$remote" rev-parse refs/tags/v0.1.0)
git -C "$remote" tag v0.2.0 "$commit"
git -C "$remote" tag -am alpha v0.1.0-alpha.3 "$commit" >/dev/null

if ! actual=$(bash "$script" "$remote" v0.1.0 "$commit"); then
    echo 'An annotated v0.1.0 on the expected commit must resolve.' >&2
    exit 1
fi
[[ $actual == "$object" ]]
[[ $(bash "$script" "$remote" v0.1.0 "$commit" "$object") == "$object" ]]

reject() {
    local output
    if output=$(bash "$script" "$remote" "$@" 2> "$tmp/err") || [[ -n $output || ! -s "$tmp/err" ]]; then
        printf 'Expected a rejection for %s without returning a tag object.\n' "$*" >&2
        exit 1
    fi
}
for tag in v0.2.0 v0.3.0 v1.0.0 v0.01.0 v0.1.0-alpha.3 v0.1.0+build 0.1.0 -v0.1.0 $'v0.1.0\n'; do
    reject "$tag" "$commit"
done
reject v0.1.0 "$other"
git -C "$remote" tag -fam 'new annotation on the same commit' v0.1.0 "$commit" >/dev/null
reject v0.1.0 "$commit" "$object"
