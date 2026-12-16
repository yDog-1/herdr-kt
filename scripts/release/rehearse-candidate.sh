#!/usr/bin/env bash
set -euo pipefail
umask 077

cd "$(dirname "$0")/../.."
version=${1:?prerelease version required}
output=${2:?new artifact directory required}
[[ $output = /* ]] || output="$PWD/$output"
manifest=scripts/release/rehearsal-manifest.py
python3 "$manifest" validate-version "$version"
if [[ ${GITHUB_EVENT_NAME:-} != workflow_dispatch || ${GITHUB_REF:-} != refs/heads/main ||
      ${GITHUB_REF_PROTECTED:-} != true || $(git rev-parse HEAD) != "${GITHUB_SHA:?event SHA required}" ]]; then
    echo 'The candidate requires the exact event checkout of a protected main dispatch.' >&2
    exit 1
fi

scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
export HOME="$scratch/home" GRADLE_USER_HOME="$scratch/gradle"
export XDG_CONFIG_HOME="$HOME/.config" XDG_CACHE_HOME="$HOME/.cache" XDG_DATA_HOME="$HOME/.local/share"
export XDG_STATE_HOME="$HOME/.local/state" XDG_RUNTIME_DIR="$scratch/runtime"
mkdir -p "$HOME" "$XDG_RUNTIME_DIR"
export JAVA_TOOL_OPTIONS="-Duser.home=$HOME"
export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0
unset ADB_VENDOR_KEYS ADB_SERVER_SOCKET ANDROID_SERIAL ANDROID_ADB_SERVER_PORT ANDROID_SDK_HOME SSH_AUTH_SOCK SSH_AGENT_PID
export PATH="/usr/sbin:$PATH"

if [[ $(uname -sm) != 'Linux x86_64' || ! -c /dev/kvm || ! -r /dev/kvm || ! -w /dev/kvm ]]; then
    echo 'The Android candidate requires Linux x86-64 and read/write access to /dev/kvm.' >&2
    exit 1
fi
emulator -accel-check
unshare --user --map-root-user --pid --fork --mount-proc --kill-child=KILL -- true
command -v sshd ssh-keygen

mkdir -- "$output"
bundle="$output/candidate"
record="$scratch/rehearsal.json"
ANDROID_RELEASE_SMOKE=true bash scripts/release/verify-maven.sh build "$bundle" "$version" --no-daemon -PreleaseDocs=true
python3 "$manifest" record "$version" "$bundle" "$record"
record_checksum=$(sha256sum "$record")
printf 'Original rehearsal record: %s\n' "$record_checksum"
python3 scripts/release/central-bundle.py preflight "$bundle" --version "$version"
python3 scripts/release/tests/publication-metadata.py "$bundle/repository"
ANDROID_RELEASE_DEVICE=true bash scripts/release/verify-maven.sh consume-live "$bundle" --no-daemon
printf '%s\n' "$record_checksum" | sha256sum --check --strict
python3 "$manifest" verify "$version" "$bundle" "$record"
mv -- "$record" "$output/rehearsal.json"
