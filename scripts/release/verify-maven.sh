#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mode=smoke
if [[ ${1:-} == build || ${1:-} == consume ]]; then
    mode=$1
    bundle=$(realpath -m "${2:?bundle path required}")
    shift 2
fi
android=${ANDROID_RELEASE_SMOKE:-false}
version=0.1.0-SNAPSHOT
if [[ $mode == build ]]; then
    version=${1:?non-SNAPSHOT version required}
    shift
    if [[ ! $version =~ ^[0-9A-Za-z][0-9A-Za-z._-]*$ || ${version^^} == *SNAPSHOT* ]]; then
        echo 'A non-SNAPSHOT version is required' >&2; exit 1
    fi
    mkdir "$bundle"
    repo="$bundle/repository"
elif [[ $mode == consume ]]; then
    metadata=$(python3 "$root/scripts/release/bundle-manifest.py" verify "$bundle")
    version=${metadata%%$'\n'*}
    android=${metadata#*$'\n'}
    repo="$bundle/repository"
else
    repo="$tmp/repository"
fi
if [[ "$android" == true ]]; then
    export ANDROID_USER_HOME="$tmp/android-user"
    mkdir -p "$ANDROID_USER_HOME"
fi
if [[ $mode != consume ]]; then
    "$root/gradlew" -p "$root" --project-cache-dir "$tmp/producer-cache" \
        "$@" -Pandroid="$android" -PreleaseVersion="$version" -PreleaseRepository="$repo" \
        -PreleaseBuildDir="$tmp/producer-build" publishAllPublicationsToReleaseTestRepository
fi
if [[ $mode == build ]]; then
    python3 "$root/scripts/release/bundle-manifest.py" write "$bundle" "$version" "$android"
    exit
fi
mkdir -p "$tmp/consumer"
(cd "$root/scripts/release/consumer" && tar --exclude=.gradle --exclude=build -cf - .) | (cd "$tmp/consumer" && tar -xf -)
tasks=(runSample)
if [[ "$android" == true ]]; then
    tasks+=(compileAndroidMain verifyAndroidArtifact)
    if [[ ${ANDROID_RELEASE_DEVICE:-true} == true ]]; then
        tasks+=(assembleAndroidDeviceTest)
    fi
fi
"$root/gradlew" -p "$tmp/consumer" --project-cache-dir "$tmp/consumer-cache" \
    "$@" -Pandroid="$android" -PreleaseVersion="$version" -PreleaseRepository="$repo" "${tasks[@]}"
if [[ "$android" == true && ${ANDROID_RELEASE_DEVICE:-true} == true ]]; then
    "$root/scripts/release/android-consumer-device.sh" "$tmp/consumer/build/outputs/apk/androidTest/output-metadata.json"
fi
