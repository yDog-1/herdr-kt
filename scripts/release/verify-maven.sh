#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cp -R "$root/scripts/release/consumer" "$tmp/consumer"

android=${ANDROID_RELEASE_SMOKE:-false}
if [[ "$android" == true ]]; then
    export ANDROID_USER_HOME="$tmp/android-user"
    mkdir -p "$ANDROID_USER_HOME"
fi
"$root/gradlew" -p "$root" --project-cache-dir "$tmp/producer-cache" \
    "$@" -Pandroid="$android" -PreleaseRepository="$tmp/repository" \
    -PreleaseBuildDir="$tmp/producer-build" publishAllPublicationsToReleaseTestRepository

tasks=(runSample)
if [[ "$android" == true ]]; then
    tasks+=(compileAndroidMain verifyAndroidArtifact assembleAndroidDeviceTest)
fi
"$root/gradlew" -p "$tmp/consumer" --project-cache-dir "$tmp/consumer-cache" \
    "$@" -Pandroid="$android" -PreleaseRepository="$tmp/repository" "${tasks[@]}"
if [[ "$android" == true ]]; then
    "$root/scripts/release/android-consumer-device.sh" "$tmp/consumer/build/outputs/apk/androidTest/output-metadata.json"
fi
