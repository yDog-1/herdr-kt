#!/usr/bin/env bash
set -euo pipefail
umask 077
unset ADB_SERVER_SOCKET ANDROID_SERIAL ANDROID_ADB_SERVER_PORT
adb_bin=$(type -P adb)
root=$(mktemp -d /tmp/herdr-android-02.XXXXXX)
emulator_pid=
stop_children() {
  local sig pid alive
  for sig in TERM KILL; do
    for pid in "$emulator_pid"; do
      [[ -n "$pid" ]] && kill -"$sig" "$pid" 2>/dev/null || :
    done
    for _ in {1..50}; do
      alive=0
      for pid in "$emulator_pid"; do
        if [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; then alive=1; fi
      done
      (( alive )) || return 0
      sleep .1
    done
  done
  echo 'private emulator did not exit' >&2
  return 1
}
cleanup() {
  local status=$?
  stop_children || status=1
  if [[ -n "${ANDROID_ADB_SERVER_PORT:-}" ]]; then
    timeout -k 2 10 python3 "$(dirname -- "${BASH_SOURCE[0]}")/../android-adb-cleanup.py" \
      "$root" "$ANDROID_ADB_SERVER_PORT" "$adb_bin" || { echo 'private adb cleanup failed' >&2; status=1; }
  fi
  timeout -k 2 10 rm -rf -- "$root" || status=1
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

export ANDROID_USER_HOME="$root/android" ANDROID_AVD_HOME="$root/avd"
ANDROID_ADB_SERVER_PORT=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
# ADB treats a numeric host as remote and will not auto-start a server there.
export ANDROID_ADB_SERVER_PORT ADB_SERVER_SOCKET="tcp:127.0.0.1:$ANDROID_ADB_SERVER_PORT"
adb_endpoint=(-H 127.0.0.1 -P "$ANDROID_ADB_SERVER_PORT")
mkdir -p "$ANDROID_AVD_HOME" "$ANDROID_USER_HOME"
# Share the emulator port lock with the Android SSH test runner.
lock_dir="${HOME}/.cache/herdr-android-e2e"
mkdir -p "$lock_dir"
[[ -O "$lock_dir" && ! -L "$lock_dir" ]] || { echo 'unsafe emulator lock directory' >&2; exit 1; }
exec 9>"$lock_dir/emulator.lock"
flock -w 300 9 || { echo 'emulator port lock deadline expired' >&2; exit 1; }

port=$(python3 -c 'import socket,sys
for p in range(15620, 16000, 2):
 a=socket.socket(); b=socket.socket()
 try: a.bind(("127.0.0.1",p)); b.bind(("127.0.0.1",p+1)); print(p); break
 except OSError: pass
 finally: a.close(); b.close()
else: sys.exit("no free emulator port pair")')
serial="emulator-$port"
avd="herdr_android_02_$(basename "$root")"
printf 'no\n' | timeout -k 5 60 avdmanager create avd -n "$avd" -k 'system-images;android-36;default;x86_64' -p "$ANDROID_AVD_HOME/$avd.avd" > "$root/avd.log" 2>&1
"$adb_bin" -L "tcp:$ANDROID_ADB_SERVER_PORT" nodaemon server 9>&- > "$root/adb.log" 2>&1 &
adb_pid=$!
for i in $(seq 1 50); do
  if ! kill -0 "$adb_pid" 2>/dev/null; then echo 'private adb server failed'; tail -20 "$root/adb.log"; exit 1; fi
  if python3 -c 'import socket,sys; s=socket.socket(); s.settimeout(.1); sys.exit(s.connect_ex(("127.0.0.1",int(sys.argv[1]))))' "$ANDROID_ADB_SERVER_PORT"; then break; fi
  sleep .1
done
emulator -avd "$avd" -no-window -no-audio -no-boot-anim -no-snapshot -no-snapshot-save -gpu swiftshader_indirect -port "$port" 9>&- > "$root/emulator.log" 2>&1 &
emulator_pid=$!
deadline=$((SECONDS+180))
while (( SECONDS < deadline )); do
  if ! kill -0 "$emulator_pid" 2>/dev/null; then echo 'emulator exited'; tail -30 "$root/emulator.log"; exit 1; fi
  boot=$(timeout -k 2 5 adb "${adb_endpoint[@]}" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || :)
  if [[ "$boot" == 1 ]]; then break; fi
  sleep 2
done
[[ "${boot:-}" == 1 ]] || { echo 'emulator readiness deadline expired'; exit 1; }
verify_avd() {
  local name
  name=$(timeout -k 2 10 adb "${adb_endpoint[@]}" -s "$serial" emu avd name | tr -d '\r' | head -1)
  [[ "$name" == "$avd" ]] || { echo 'unexpected emulator AVD' >&2; exit 1; }
}
verify_avd
apk=$(python3 -c 'import json,os,sys
p=sys.argv[1]; files=[x["outputFile"] for x in json.load(open(p))["elements"]]
if len(files)!=1 or os.path.basename(files[0])!=files[0] or not files[0].endswith(".apk"): sys.exit("expected one APK")
p=os.path.abspath(os.path.join(os.path.dirname(p),files[0]));
if not os.path.isfile(p): sys.exit("missing APK")
print(p)' "$1")
timeout -k 5 60 adb "${adb_endpoint[@]}" -s "$serial" install -r "$apk"
verify_avd
run_test() {
  timeout -k 5 45 adb "${adb_endpoint[@]}" -s "$serial" shell am instrument -w "$@" example.consumer.test/example.consumer.ReleaseInstrumentation
}
run_test -e negative true > "$root/negative"
grep -F 'decoded message mismatch' "$root/negative" >/dev/null
grep -Fx 'INSTRUMENTATION_CODE: 0' "$root/negative" >/dev/null
run_test > "$root/positive"
grep -Fx 'INSTRUMENTATION_RESULT: result=MAVEN_ANDROID_PASS' "$root/positive" >/dev/null
grep -Fx 'INSTRUMENTATION_CODE: -1' "$root/positive" >/dev/null
echo 'Maven Android consumer negative and positive controls passed'
