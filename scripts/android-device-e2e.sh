#!/usr/bin/env bash
set -euo pipefail
umask 077
unset ADB_SERVER_SOCKET ANDROID_SERIAL ANDROID_ADB_SERVER_PORT
adb_bin=$(type -P adb)
root=$(mktemp -d /tmp/herdr-android-02.XXXXXX)
emulator_pid= sshd_pid= socket_pid= core=
streamlocal_smoke=${HERDR_ANDROID_STREAMLOCAL_SMOKE:-false}
core_env=()
stop_children() {
  local sig pid alive
  for sig in TERM KILL; do
    for pid in "$emulator_pid" "$sshd_pid" "$socket_pid"; do
      [[ -n "$pid" ]] && kill -"$sig" "$pid" 2>/dev/null || :
    done
    for _ in {1..50}; do
      alive=0
      for pid in "$emulator_pid" "$sshd_pid" "$socket_pid"; do
        if [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; then alive=1; fi
      done
      (( alive )) || return 0
      sleep .1
    done
  done
  echo 'private emulator or sshd did not exit' >&2
  return 1
}
cleanup() {
  local status=$?
  if [[ -n "$core" ]]; then timeout -k 2 15 "${core_env[@]}" "$core" server stop >/dev/null 2>&1 || :; fi
  stop_children || status=1
  if [[ -n "${ANDROID_ADB_SERVER_PORT:-}" ]]; then
    timeout -k 2 10 python3 "$(dirname -- "${BASH_SOURCE[0]}")/android-adb-cleanup.py" \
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
export HOME_FOR_CORE="$root/home" XDG_RUNTIME_FOR_CORE="$root/run" XDG_STATE_FOR_CORE="$root/state" XDG_CONFIG_FOR_CORE="$root/config" XDG_CACHE_FOR_CORE="$root/cache" XDG_DATA_FOR_CORE="$root/data" SESSION_FOR_CORE="test-android-$(basename "$root")"
core_env=(env "HOME=$HOME_FOR_CORE" "XDG_RUNTIME_DIR=$XDG_RUNTIME_FOR_CORE" "XDG_STATE_HOME=$XDG_STATE_FOR_CORE" "XDG_CONFIG_HOME=$XDG_CONFIG_FOR_CORE" "XDG_CACHE_HOME=$XDG_CACHE_FOR_CORE" "XDG_DATA_HOME=$XDG_DATA_FOR_CORE" "HC_SESSION=$SESSION_FOR_CORE")
mkdir -p "$ANDROID_AVD_HOME" "$ANDROID_USER_HOME" "$root/home" "$root/run" "$root/state" "$root/config" "$root/cache" "$root/data"

source "$(dirname -- "${BASH_SOURCE[0]}")/android-emulator-lock.sh"

# A release consumer supplies its own APK metadata; otherwise build the source test.
if (( $# )); then
  metadata=$1
  package=example.consumer.test
  runner=example.consumer.ReleaseInstrumentation
  marker=MAVEN_ANDROID_SSH_CORE_PASS
else
  timeout -k 10 600 ./gradlew -Pandroid=true --rerun-tasks assembleAndroidDeviceTest 9>&-
  metadata=build/outputs/apk/androidTest/output-metadata.json
  package=jp.ydog.herdr.kt.test
  runner=jp.ydog.herdr.kt.AndroidSshInstrumentation
  marker=ANDROID_SSH_CORE_PASS
fi
apk=$(python3 -c 'import json,os,sys
p=sys.argv[1]
d=json.load(open(p)); files=[x["outputFile"] for x in d["elements"]]
if len(files)!=1 or os.path.basename(files[0])!=files[0] or not files[0].endswith(".apk"): sys.exit("expected one APK in Android output metadata")
p=os.path.abspath(os.path.join(os.path.dirname(p),files[0]));
if not os.path.isfile(p): sys.exit("assembled APK is missing")
print(p)' "$metadata")

ssh-keygen -q -t rsa -b 3072 -N '' -f "$root/host"
ssh-keygen -q -t rsa -b 3072 -N '' -f "$root/client"
if [[ "$streamlocal_smoke" == true ]]; then
  [[ $# == 0 ]] || { echo 'streamlocal smoke does not support consumer APKs' >&2; exit 1; }
  printf 'restrict,port-forwarding %s\n' "$(<"$root/client.pub")" > "$root/authorized_keys"
  python3 -u - "$root/peer.sock" <<'PY' 9>&- >"$root/socket.log" 2>&1 &
import socket, sys
s = socket.socket(socket.AF_UNIX)
s.bind(sys.argv[1])
s.listen(1)
s.settimeout(300)
with s:
    conn, _ = s.accept()
    with conn:
        conn.settimeout(30)
        data = b''
        while len(data) < 4096:
            chunk = conn.recv(4096 - len(data))
            if not chunk:
                raise RuntimeError('premature EOF')
            data += chunk
        conn.sendall(data[::-1])
PY
  socket_pid=$!
  for i in $(seq 1 50); do
    [[ -S "$root/peer.sock" ]] && break
    kill -0 "$socket_pid" 2>/dev/null || { echo 'socket fixture exited'; exit 1; }
    sleep .1
  done
  [[ -S "$root/peer.sock" ]] || { echo 'socket fixture not ready'; exit 1; }
else
  curl --max-time 45 -fsSL https://releases.herdr.dev/core/0.1.23/herdr-core-linux-x86_64.tar.gz -o "$root/core.tar.gz"
  printf '%s  %s\n' c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d "$root/core.tar.gz" | sha256sum -c -
  tar -xzf "$root/core.tar.gz" -C "$root"
  core="$root/herdr-core"
  "$core" --version
  printf '#!/bin/sh\nexport HOME="%s" XDG_RUNTIME_DIR="%s" XDG_STATE_HOME="%s" XDG_CONFIG_HOME="%s" XDG_CACHE_HOME="%s" XDG_DATA_HOME="%s" HC_SESSION="%s"\nexec "%s" connect\n' "$HOME_FOR_CORE" "$XDG_RUNTIME_FOR_CORE" "$XDG_STATE_FOR_CORE" "$XDG_CONFIG_FOR_CORE" "$XDG_CACHE_FOR_CORE" "$XDG_DATA_FOR_CORE" "$SESSION_FOR_CORE" "$core" > "$root/connect"
  chmod 700 "$root/connect"
  printf 'restrict,command="%s/connect" %s\n' "$root" "$(<"$root/client.pub")" > "$root/authorized_keys"
fi
sshport=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
printf 'Port %s\nListenAddress 127.0.0.1\nHostKey %s/host\nPidFile %s/sshd.pid\nAuthorizedKeysFile %s/authorized_keys\nStrictModes no\nUsePAM no\nPasswordAuthentication no\nKbdInteractiveAuthentication no\nPubkeyAuthentication yes\nAuthenticationMethods publickey\nHostKeyAlgorithms rsa-sha2-512,rsa-sha2-256\nPubkeyAcceptedAlgorithms rsa-sha2-512,rsa-sha2-256\nPrintMotd no\nLogLevel ERROR\n' "$sshport" "$root" "$root" "$root" > "$root/sshd_config"
if [[ "$streamlocal_smoke" == true ]]; then
  # Test-only trusted loopback fixture: OpenSSH shares local TCP and streamlocal permissions.
  printf 'AllowTcpForwarding local\nAllowStreamLocalForwarding local\nMaxSessions 0\n' >> "$root/sshd_config"
fi
timeout -k 2 10 sshd -t -f "$root/sshd_config"
"$(command -v sshd)" -D -e -f "$root/sshd_config" 9>&- >"$root/sshd.log" 2>&1 &
sshd_pid=$!
if ! python3 "$(dirname -- "${BASH_SOURCE[0]}")/android-ssh-readiness.py" host "$sshport" 5; then
  if ! kill -0 "$sshd_pid" 2>/dev/null; then
    echo 'OpenSSH fixture exited before accepting connections' >&2
  fi
  exit 1
fi
if [[ "$streamlocal_smoke" != true ]]; then
  printf '[127.0.0.1]:%s %s\n' "$sshport" "$(<"$root/host.pub")" > "$root/known_hosts"
  ssh_options=(-F /dev/null -o BatchMode=yes -o IdentitiesOnly=yes -o StrictHostKeyChecking=yes -o "UserKnownHostsFile=$root/known_hosts" -i "$root/client" -p "$sshport")
  if timeout -k 2 10 ssh "${ssh_options[@]}" -o ExitOnForwardFailure=yes -N -R 127.0.0.1:0:127.0.0.1:22 "$(id -un)@127.0.0.1" >"$root/forward-test" 2>&1; then
    echo 'test key unexpectedly allowed remote forwarding' >&2; exit 1
  fi
  grep -qi 'remote port forwarding failed' "$root/forward-test" || { echo 'could not verify forwarding restriction' >&2; exit 1; }
  if timeout -k 2 10 ssh "${ssh_options[@]}" -tt "$(id -un)@127.0.0.1" not-the-fixture </dev/null >"$root/pty-test" 2>&1; then
    echo 'test key unexpectedly allowed a PTY' >&2; exit 1
  fi
  grep -qi 'PTY allocation request failed' "$root/pty-test" || { echo 'could not verify PTY restriction' >&2; exit 1; }
fi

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
python3 "$(dirname -- "${BASH_SOURCE[0]}")/android-ssh-readiness.py" guest "$sshport" 15 "$adb_bin" "$ANDROID_ADB_SERVER_PORT" "$serial"
timeout -k 5 60 adb "${adb_endpoint[@]}" -s "$serial" install -r "$apk"
verify_avd
hostkey=$(awk '{print $2}' "$root/host.pub")
if [[ ${HERDR_ANDROID_SSH_FAILURE_CONTROLS:-false} == true && "$streamlocal_smoke" != true ]]; then
  ssh-keygen -q -t rsa -b 3072 -N '' -f "$root/unauthorized"
  wrong_control_key=$(awk '{print $2}' "$root/unauthorized.pub")
  for control in host-key authentication invalid-port core-rpc; do
    control_key="$root/client" control_hostkey="$hostkey" control_port="$sshport"
    category=SSH_OTHER_FAILURE
    control_args=() expected_extra=()
    case "$control" in
      host-key) control_hostkey="$wrong_control_key"; category=SSH_HOST_KEY_REJECTED ;;
      authentication) control_key="$root/unauthorized"; category=SSH_AUTHENTICATION_FAILED ;;
      invalid-port) control_port=invalid ;;
      core-rpc)
        control_args=(-e coreRpcError true)
        expected_extra=('INSTRUMENTATION_RESULT: rpcErrorCode=-32000')
        ;;
    esac
    if ! timeout -k 5 30 adb "${adb_endpoint[@]}" -s "$serial" exec-in run-as "$package" sh -c 'mkdir -p files; umask 077; cat > files/client_key' < "$control_key" > "$root/control-copy" 2>&1; then
      echo "$control: failed to install control key" >&2; exit 1
    fi
    if ! timeout -k 5 45 adb "${adb_endpoint[@]}" -s "$serial" shell am instrument -w -e ssh true -e port "$control_port" -e hostKey "$control_hostkey" -e user "$(id -un)" -e command not-the-fixture "${control_args[@]}" "$package/$runner" > "$root/control-result" 2>&1; then
      echo "$control: instrumentation command failed" >&2; exit 1
    fi
    if ! python3 - "$root/control-result" "$category" "${expected_extra[@]}" <<'PY_CHECK'
import pathlib, sys
lines = pathlib.Path(sys.argv[1]).read_text(errors='replace').replace('\r', '').splitlines()
expected = ['INSTRUMENTATION_RESULT: failure=' + sys.argv[2], 'INSTRUMENTATION_CODE: 0', *sys.argv[3:]]
sys.exit(0 if sorted(lines) == sorted(expected) else 1)
PY_CHECK
    then
      echo "$control: sanitized failure or canceled code mismatch" >&2; exit 1
    fi
    echo "$control: $category confirmed"
  done
fi
timeout -k 5 30 adb "${adb_endpoint[@]}" -s "$serial" exec-in run-as "$package" sh -c 'mkdir -p files; umask 077; cat > files/client_key' < "$root/client"
if [[ "$marker" == MAVEN_ANDROID_SSH_CORE_PASS ]]; then
  wrongkey=$(awk '{print $2}' "$root/client.pub")
  timeout -k 5 45 adb "${adb_endpoint[@]}" -s "$serial" shell am instrument -w -e ssh true -e wrongHostKey true -e port "$sshport" -e hostKey "$wrongkey" -e user "$(id -un)" -e command not-the-fixture "$package/$runner" | tee "$root/wrong-host-result"
  grep -Fx 'INSTRUMENTATION_RESULT: result=MAVEN_ANDROID_SSH_HOST_KEY_REJECTED' "$root/wrong-host-result" >/dev/null
  grep -Fx 'INSTRUMENTATION_CODE: -1' "$root/wrong-host-result" >/dev/null
  timeout -k 5 30 adb "${adb_endpoint[@]}" -s "$serial" exec-in run-as "$package" sh -c 'mkdir -p files; umask 077; cat > files/client_key' < "$root/client"
fi
if [[ "$streamlocal_smoke" == true ]]; then
  marker=ANDROID_SSH_STREAMLOCAL_SDK_PASS
  timeout -k 5 45 adb "${adb_endpoint[@]}" -s "$serial" shell am instrument -w -e streamlocalSmoke true -e port "$sshport" -e hostKey "$hostkey" -e user "$(id -un)" -e socketPath "$root/peer.sock" "$package/$runner" | tee "$root/result"
  if ! grep -Fx "INSTRUMENTATION_RESULT: result=$marker" "$root/result" >/dev/null; then
    echo 'streamlocal fixture diagnostics:' >&2
    tail -n 30 "$root/socket.log" >&2
    tail -n 100 "$root/sshd.log" >&2
    exit 1
  fi
  wait "$socket_pid"
  socket_pid=
else
  probe_args=()
  if [[ "$marker" == ANDROID_SSH_CORE_PASS ]]; then
    probe_args=(-e probeHostKey true)
  fi
  timeout -k 5 45 adb "${adb_endpoint[@]}" -s "$serial" shell am instrument -w -e ssh true -e port "$sshport" -e hostKey "$hostkey" -e user "$(id -un)" -e command not-the-fixture "${probe_args[@]}" "$package/$runner" | tee "$root/result"
  if [[ "$marker" == ANDROID_SSH_CORE_PASS ]]; then
    grep -Fx 'INSTRUMENTATION_RESULT: hostKeyProbe=ANDROID_SSH_HOST_KEY_PROBE_PASS' "$root/result" >/dev/null
  fi
fi
grep -Fx "INSTRUMENTATION_RESULT: result=$marker" "$root/result" >/dev/null
grep -Fx 'INSTRUMENTATION_CODE: -1' "$root/result" >/dev/null
