#!/usr/bin/env bash
# Applies one mutation at a time, runs the named test, and restores the files.
set -uo pipefail
cd "$(dirname "$0")/../../.." || exit 1
export JAVA_HOME=/nix/store/3wjagmg92qd8i4sn8qqgv74781iwgag7-openjdk-17.0.21.1+2/lib/openjdk
export PATH=$JAVA_HOME/bin:$PATH
export HERDR_CORE_BIN=/tmp/herdr-core-official-0123.V2SilE/herdr-core
EV=src/jvmTest/kotlin/dev/herdr/sdk/conformance/PinnedCoreEventsContractTest.kt
SES=src/jvmTest/kotlin/dev/herdr/sdk/conformance/PinnedCoreSessionContractTest.kt
OUT=.audit/kotlin-b-events/mutations
mkdir -p "$OUT"
cp "$EV" "$OUT/PinnedCoreEventsContractTest.kt.orig"
cp "$SES" "$OUT/PinnedCoreSessionContractTest.kt.orig"
restore() { cp "$OUT/PinnedCoreEventsContractTest.kt.orig" "$EV"; cp "$OUT/PinnedCoreSessionContractTest.kt.orig" "$SES"; }
trap restore EXIT

STATUS=PinnedCoreEventsContractTest.statusWordsAndTurnsAreKeptExactlyAndResetOnExit
MISSED=PinnedCoreEventsContractTest.slowSubscriberGetsMissedAndAFreshSnapshot
STOP=PinnedCoreSessionContractTest.finishedTerminalsAndIdsSurviveServerStop

mutate() { # name, file-var, old|||new, test; ONLY=<name> runs just that one
  local name=$1 file=$2 patch=$3 test=$4
  if [ -n "${ONLY:-}" ] && [ "$name" != "$ONLY" ]; then return; fi
  file="${!file}"
  if ! python3 - "$file" "$patch" <<'PY'
import sys
path, patch = sys.argv[1], sys.argv[2]
old, new = patch.split("|||")
s = open(path).read()
if old not in s:
    sys.exit("mutation target not found: " + old[:70])
open(path, "w").write(s.replace(old, new, 1))
PY
  then echo "$name SETUP-FAILED"; restore; return; fi
  ./gradlew jvmCoreTest --offline --tests "dev.herdr.sdk.conformance.$test" --rerun-tasks > "$OUT/$name.log" 2>&1
  local code=$?
  if [ $code -eq 0 ]; then echo "$name UNEXPECTED-PASS $test"
  elif grep -q "FAILED" "$OUT/$name.log"; then echo "$name fails $test"
  else echo "$name ERROR $test (see log)"; fi
  restore
}

# status words and turns: record semantics
mutate e1-idle-turn    EV 'assertEquals(0, idle.intValue("turn")|||assertEquals(1, idle.intValue("turn")' "$STATUS"
mutate e2-reported     EV 'assertEquals(true, idle["reported"]!!|||assertEquals(false, idle["reported"]!!' "$STATUS"
mutate e3-progress     EV 'progress=40; w b|||progress=41; w b' "$STATUS"
mutate e4-msg-base64   EV 'assertEquals("All done"|||assertEquals("QWxsIGRvbmU="' "$STATUS"
mutate e5-app-replaced EV 'assertFalse("app" in done.report()!!|||assertTrue("app" in done.report()!!' "$STATUS"
mutate e6-exit-reset   EV 'assertEquals("null", finished["status"]!!|||assertEquals("done", finished["status"]!!' "$STATUS"
mutate e7-turn-two     EV 'assertEquals(2, finished.intValue("turn")|||assertEquals(1, finished.intValue("turn")' "$STATUS"
mutate e8-exit-code    EV 'w d; exit 3|||w d; exit 0' "$STATUS"

# missed recovery and fresh snapshot
mutate e9-flood-small  EV '-lt 3000 ]|||-lt 20 ]' "$MISSED"
mutate e10-queue-bound EV 'assertTrue(missedSeq > PLAIN_QUEUE|||assertTrue(missedSeq > 100_000L' "$MISSED"
mutate e11-missed-id   EV 'assertFalse("id" in notice, "notifications carry no ID|||assertTrue("id" in notice, "notifications carry no ID' "$MISSED"
mutate e12-snapshot    EV 'it.report()?.textValue("state") == "done"|||it.report()?.textValue("state") == "working"' "$MISSED"
mutate e13-snapshot-seq EV 'assertTrue(missedSeq >= lastSeq|||assertTrue(missedSeq < lastSeq' "$MISSED"
mutate e14-beat        EV 'assertTrue(beat.longValue("seq")!! >= doneSeq|||assertTrue(beat.longValue("seq")!! > doneSeq!! * 2' "$MISSED"

# finished terminals and ids survive server stop
mutate s1-state        SES 'assertEquals("finished", kept.textValue("state"))|||assertEquals("live", kept.textValue("state"))' "$STOP"
mutate s2-reason       SES 'assertEquals("server_stop", kept.textValue("reason"))|||assertEquals("exited", kept.textValue("reason"))' "$STOP"
mutate s3-exit-null    SES 'assertEquals("null", kept["exit_code"]!!|||assertEquals("0", kept["exit_code"]!!' "$STOP"
mutate s4-output       SES 'assertEquals("bye", read.textValue("text")|||assertEquals("hi", read.textValue("text")' "$STOP"
mutate s5-first-id     SES 'assertEquals("t1", done.textValue("address")|||assertEquals("t9", done.textValue("address")' "$STOP"
mutate s6-next-id      SES 'assertEquals("t3", next.textValue("address")|||assertEquals("t4", next.textValue("address")' "$STOP"
mutate s7-stop-removed SES '            core.stopServer()|||            Thread.sleep(0)' "$STOP"
