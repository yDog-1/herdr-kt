#!/usr/bin/env bash
set -euo pipefail

remote=${1:?Git remote required}
tag=${2:?Release tag required}
commit=${3:?Expected commit required}
expected_object=${4:-}

if [[ ! $tag =~ ^v0\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ || ${#tag} -gt 81 ]]; then
    echo 'Expected a suffix-free release tag v0.MINOR.PATCH (version at most 80 characters).' >&2
    exit 1
fi

ref="refs/tags/$tag"
if ! refs=$(git ls-remote --exit-code -- "$remote" "$ref" "$ref^{}"); then
    printf 'Cannot resolve %s on the release remote.\n' "$ref" >&2
    exit 1
fi
object=$(awk -v ref="$ref" '$2 == ref {print $1}' <<< "$refs")
peeled=$(awk -v ref="$ref^{}" '$2 == ref {print $1}' <<< "$refs")
if [[ ! $object =~ ^[0-9a-f]{40}$ || ! $peeled =~ ^[0-9a-f]{40}$ || $peeled != "$commit" ]]; then
    printf '%s must be an annotated tag for commit %s.\n' "$ref" "$commit" >&2
    exit 1
fi
if [[ -n $expected_object && $object != "$expected_object" ]]; then
    printf '%s changed after release verification.\n' "$ref" >&2
    exit 1
fi
printf '%s\n' "$object"
