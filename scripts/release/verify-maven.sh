#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cp -R "$root/scripts/release/consumer" "$tmp/consumer"

android=${ANDROID_RELEASE_SMOKE:-false}
"$root/gradlew" -p "$root" --project-cache-dir "$tmp/producer-cache" \
    "$@" -Pandroid="$android" -PreleaseRepository="$tmp/repository" \
    -PreleaseBuildDir="$tmp/producer-build" publishAllPublicationsToReleaseTestRepository

tasks=(runSample)
if [[ "$android" == true ]]; then
    tasks+=(compileAndroidMain verifyAndroidArtifact)
fi
"$root/gradlew" -p "$tmp/consumer" --project-cache-dir "$tmp/consumer-cache" \
    "$@" -Pandroid="$android" -PreleaseRepository="$tmp/repository" "${tasks[@]}"
