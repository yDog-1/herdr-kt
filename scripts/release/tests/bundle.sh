#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/../../.." && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/project/scripts/release"
cp "$root/scripts/release/verify-maven.sh" "$root/scripts/release/bundle-manifest.py" "$tmp/project/scripts/release/"
cp -R "$root/scripts/release/consumer" "$tmp/project/scripts/release/"
mkdir -p "$tmp/project/scripts/build-03"
cat > "$tmp/project/scripts/build-03/lifecycle.py" <<'PYTEST'
import os, sys
from pathlib import Path
assert os.environ['TMPDIR'] == '/tmp'
assert sys.argv[1] == '--workload-command'
assert sys.argv[-1] == 'example.usage.UsageSampleKt'
assert Path(sys.argv[-2].split(':')[0], 'compiled').is_file()
Path(os.environ['LIVE_MARKER']).touch()
PYTEST
cat > "$tmp/project/gradlew" <<'GRADLE'
#!/usr/bin/env bash
set -euo pipefail
while (( $# )); do
    arg=$1
    shift
    if [[ $arg == -p ]]; then cd "$1"; shift; continue; fi
    case "$arg" in
        -PreleaseRepository=*) repo=${arg#*=} ;;
        -PreleaseVersion=*) version=${arg#*=} ;;
        publishAllPublicationsToReleaseTestRepository) publish=true ;;
        usageSampleDistribution) live=true ;;
    esac
done
if [[ ${publish:-false} == true ]]; then
    for artifact in herdr-kt herdr-kt-jvm; do
        dir="$repo/jp/ydog/herdr-kt/$artifact/$version"
        mkdir -p "$dir"
        for ext in pom module jar; do printf '%s' "$version" > "$dir/$artifact-$version.$ext"; done
    done
else
    [[ -d "$repo/jp/ydog/herdr-kt/herdr-kt-jvm/$version" ]]
    touch "$MARKER"
    if [[ ${live:-false} == true ]]; then
        mkdir -p build/usage-sample/classes
        touch build/usage-sample/classes/compiled
    fi
fi
GRADLE
chmod +x "$tmp/project/gradlew"
export MARKER="$tmp/consumed"
script="$tmp/project/scripts/release/verify-maven.sh"
"$script" build "$tmp/bundle" 0.1.0-alpha.1
"$script" consume "$tmp/bundle"
[[ -f "$MARKER" ]]
rm "$MARKER"
export LIVE_MARKER="$tmp/live"
export JAVA_HOME="$tmp/fake-jdk"
"$script" consume-live "$tmp/bundle"
[[ -f "$LIVE_MARKER" ]]
rm "$MARKER" "$LIVE_MARKER"
if "$script" build "$tmp/bundle" 0.1.0-alpha.1; then exit 1; fi
printf tampered >> "$tmp/bundle/repository/jp/ydog/herdr-kt/herdr-kt-jvm/0.1.0-alpha.1/herdr-kt-jvm-0.1.0-alpha.1.jar"
if "$script" consume "$tmp/bundle" || [[ -e "$MARKER" ]]; then exit 1; fi
printf '0.1.0-alpha.1' > "$tmp/bundle/repository/jp/ydog/herdr-kt/herdr-kt-jvm/0.1.0-alpha.1/herdr-kt-jvm-0.1.0-alpha.1.jar"
touch "$tmp/bundle/repository/extra"
if "$script" consume "$tmp/bundle" || [[ -e "$MARKER" ]]; then exit 1; fi
rm "$tmp/bundle/repository/extra" "$tmp/bundle/repository/jp/ydog/herdr-kt/herdr-kt-jvm/0.1.0-alpha.1/herdr-kt-jvm-0.1.0-alpha.1.jar"
if "$script" consume "$tmp/bundle" || [[ -e "$MARKER" ]]; then exit 1; fi
if "$script" build "$tmp/snapshot" 0.1.0-SNAPSHOT; then exit 1; fi
"$script"
rm "$MARKER"

"$script" build "$tmp/clean" 0.1.0-alpha.1
for field_value in 'version 0.2.0' 'version 1.+' 'android true' 'android invalid'; do
    read -r field value <<< "$field_value"
    cp "$tmp/clean/manifest.json" "$tmp/original"
    python3 - "$tmp/clean/manifest.json" "$field" "$value" <<'PYTEST'
import json, sys
p, field, value = sys.argv[1:]
d = json.load(open(p)); d[field] = value
open(p, 'w').write(json.dumps(d))
PYTEST
    if "$script" consume "$tmp/clean" || [[ -e "$MARKER" ]]; then exit 1; fi
    mv "$tmp/original" "$tmp/clean/manifest.json"
done
rm "$tmp/clean/repository/jp/ydog/herdr-kt/herdr-kt/0.1.0-alpha.1/herdr-kt-0.1.0-alpha.1.module"
if python3 "$tmp/project/scripts/release/bundle-manifest.py" write "$tmp/clean" 0.1.0-alpha.1 false; then exit 1; fi
python3 - "$tmp/clean/manifest.json" <<'PYTEST'
import json, sys
p = sys.argv[1]; d = json.load(open(p))
d['files'] = {k: v for k, v in d['files'].items() if not k.endswith('herdr-kt-0.1.0-alpha.1.module')}
open(p, 'w').write(json.dumps(d))
PYTEST
if "$script" consume "$tmp/clean" || [[ -e "$MARKER" ]]; then exit 1; fi
ln -s "$tmp/referent" "$tmp/dangling"
if "$script" build "$tmp/dangling" 0.1.0-alpha.1 || [[ -e "$tmp/referent" ]]; then exit 1; fi
