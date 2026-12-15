#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/../../.." && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/project/scripts/release"
cp "$root/scripts/release/verify-maven.sh" "$root/scripts/release/bundle-manifest.py" "$tmp/project/scripts/release/"
cp -R "$root/scripts/release/consumer" "$tmp/project/scripts/release/"
cat > "$tmp/project/gradlew" <<'GRADLE'
#!/usr/bin/env bash
set -euo pipefail
for arg in "$@"; do
    case "$arg" in
        -PreleaseRepository=*) repo=${arg#*=} ;;
        -PreleaseVersion=*) version=${arg#*=} ;;
        publishAllPublicationsToReleaseTestRepository) publish=true ;;
    esac
done
if [[ ${publish:-false} == true ]]; then
    mkdir -p "$repo/sdk"
    printf '%s' "$version" > "$repo/sdk/artifact.jar"
else
    [[ $(cat "$repo/sdk/artifact.jar") == "$version" ]]
    touch "$MARKER"
fi
GRADLE
chmod +x "$tmp/project/gradlew"
export MARKER="$tmp/consumed"
script="$tmp/project/scripts/release/verify-maven.sh"
"$script" build "$tmp/bundle" 0.1.0-alpha.1
"$script" consume "$tmp/bundle"
[[ -f "$MARKER" ]]
rm "$MARKER"
if "$script" build "$tmp/bundle" 0.1.0-alpha.1; then exit 1; fi
printf tampered >> "$tmp/bundle/repository/sdk/artifact.jar"
if "$script" consume "$tmp/bundle" || [[ -e "$MARKER" ]]; then exit 1; fi
printf '0.1.0-alpha.1' > "$tmp/bundle/repository/sdk/artifact.jar"
touch "$tmp/bundle/repository/extra"
if "$script" consume "$tmp/bundle" || [[ -e "$MARKER" ]]; then exit 1; fi
rm "$tmp/bundle/repository/extra" "$tmp/bundle/repository/sdk/artifact.jar"
if "$script" consume "$tmp/bundle" || [[ -e "$MARKER" ]]; then exit 1; fi
if "$script" build "$tmp/snapshot" 0.1.0-SNAPSHOT; then exit 1; fi
