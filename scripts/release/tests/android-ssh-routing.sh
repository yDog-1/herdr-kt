#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/../../.." && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/project/scripts/release"
cp -R "$root/scripts/release/consumer" "$tmp/project/scripts/release/"
cp "$root/scripts/release/verify-maven.sh" "$tmp/project/scripts/release/"
printf '#!/bin/sh\nexit 0\n' > "$tmp/project/gradlew"
printf '#!/bin/sh\nexit 0\n' > "$tmp/project/scripts/release/android-consumer-device.sh"
printf '#!/bin/sh\nprintf "%%s\\n" "$*" > "$MARKER"\nexit "${FIXTURE_STATUS:-0}"\n' > "$tmp/project/scripts/android-device-e2e.sh"
chmod +x "$tmp/project/gradlew" "$tmp/project/scripts/release/android-consumer-device.sh" "$tmp/project/scripts/android-device-e2e.sh"
export MARKER="$tmp/called" ANDROID_RELEASE_SMOKE=true
"$tmp/project/scripts/release/verify-maven.sh"
if [[ ! -s "$MARKER" ]]; then echo 'packaged Android SSH fixture was not invoked' >&2; exit 1; fi
rm "$MARKER"
if FIXTURE_STATUS=1 "$tmp/project/scripts/release/verify-maven.sh"; then echo 'SSH fixture failure was ignored' >&2; exit 1; fi
[[ -s "$MARKER" ]]
