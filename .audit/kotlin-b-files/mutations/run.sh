#!/usr/bin/env bash
# Applies one mutation at a time to the file contract test, runs the named test, restores the file.
set -uo pipefail
cd "$(dirname "$0")/../../.." || exit 1
export JAVA_HOME=/nix/store/3wjagmg92qd8i4sn8qqgv74781iwgag7-openjdk-17.0.21.1+2/lib/openjdk
export PATH=$JAVA_HOME/bin:$PATH
export HERDR_CORE_BIN=/tmp/herdr-core-official-0123.V2SilE/herdr-core
FILE=src/jvmTest/kotlin/dev/herdr/sdk/conformance/PinnedCoreFileContractTest.kt
OUT=.audit/kotlin-b-files/mutations
mkdir -p "$OUT"
cp "$FILE" "$OUT/PinnedCoreFileContractTest.kt.orig"

T1=PinnedCoreFileContractTest.filesAreWrittenReadAndEditedThroughTheRpc
T2=PinnedCoreFileContractTest.writeSwapsTheFileInWholeAndKeepsWhatItWas
T3=PinnedCoreFileContractTest.editRulesMatchOnceInTheOriginalAndNeverOverlap
T3B=PinnedCoreFileContractTest.editRefusalsLeaveTheFileUntouched
T4=PinnedCoreFileContractTest.readsGiveWholeLinesFromAnOffsetWithinTheByteCap

mutate() { # name, old|||new, test
  local name=$1 patch=$2 method=$3
  python3 - "$FILE" "$patch" <<'PY'
import sys
path, patch = sys.argv[1], sys.argv[2]
old, new = patch.split("|||")
s = open(path).read()
if s.count(old) != 1:
    sys.exit("mutation target count %d: %r" % (s.count(old), old[:70]))
open(path, "w").write(s.replace(old, new, 1))
PY
  if [ $? -ne 0 ]; then echo "$name SETUP-FAILED"; cp "$OUT/PinnedCoreFileContractTest.kt.orig" "$FILE"; return; fi
  ./gradlew jvmCoreTest --tests "dev.herdr.sdk.conformance.$method" --rerun-tasks --offline \
    > "$OUT/$name.log" 2>&1
  local code=$?
  if [ $code -eq 0 ]; then
    echo "$name UNEXPECTED-PASS $method"
  elif grep -q "FAILED" "$OUT/$name.log"; then
    echo "$name fails $method"
  else
    echo "$name ERROR $method (see log)"
  fi
  cp "$OUT/PinnedCoreFileContractTest.kt.orig" "$FILE"
}

# write, read, edit over the RPC
mutate m1-write-path 'assertEquals(file.toString(), result.textValue("path"), "the reply names the absolute file: $written")|||assertEquals("src/lib.rs", result.textValue("path"), "the reply names the absolute file: $written")' $T1
mutate m2-write-bytes 'assertEquals(source.toByteArray().size, result.intValue("bytes"))|||assertEquals(source.toByteArray().size + 1, result.intValue("bytes"))' $T1
mutate m3-read-last 'assertEquals(18_000, whole.intValue("last"))|||assertEquals(17_999, whole.intValue("last"))' $T1
mutate m4-part-first 'assertEquals(4, part.intValue("first"))|||assertEquals(5, part.intValue("first"))' $T1
mutate m5-part-text 'assertEquals(threeLines, part.textValue("text"), "an offset and limit give whole lines")|||assertEquals(threeLines + "x", part.textValue("text"), "an offset and limit give whole lines")' $T1
mutate m6-edit-bytes 'assertEquals(edited.toByteArray().size, editReply.intValue("bytes"))|||assertEquals(edited.toByteArray().size + 1, editReply.intValue("bytes"))' $T1
mutate m7-edit-count 'contains("6001 times")|||contains("6000 times")' $T1
mutate m8-all-or-none 'assertEquals(edited, Files.readString(file), "all or none leaves the file untouched")|||assertEquals(source, Files.readString(file), "all or none leaves the file untouched")' $T1

# whole swap through links
mutate m9-link-path 'assertEquals(script.toString(), throughLink.textValue("path"), "the reply names the link'"'"'s target")|||assertEquals(dir.resolve("link").toString(), throughLink.textValue("path"), "the reply names the link'"'"'s target")' $T2
mutate m10-mode '                PosixFilePermissions.fromString("rwxr-x---"),
                Files.getPosixFilePermissions(script),|||                PosixFilePermissions.fromString("rwxr-xr-x"),
                Files.getPosixFilePermissions(script),' $T2
mutate m11-link-stays 'assertTrue(Files.isSymbolicLink(dir.resolve("link")), "the link stays a link")|||assertTrue(!Files.isSymbolicLink(dir.resolve("link")), "the link stays a link")' $T2
mutate m12-temp-left 'listOf("link", "run.sh"),|||listOf("link", "run.sh", ".run.sh.hc"),' $T2
mutate m13-dangling-path 'assertEquals(dir.resolve("later.sh").toString(), dangling.textValue("path"))|||assertEquals(dir.resolve("dangling").toString(), dangling.textValue("path"))' $T2
mutate m14-not-found 'assertEquals("not_found", missing.errorKind())|||assertEquals("not_text", missing.errorKind())' $T2
mutate m15-not-text 'assertEquals("not_text", notText.errorKind())|||assertEquals("not_found", notText.errorKind())' $T2
mutate m16-fifo-kind 'assertEquals("invalid_params", piped.errorKind())|||assertEquals("io", piped.errorKind())' $T2
mutate m17-huge-code 'assertEquals(-32602, tooLong.errorCode(), "a file over 64 MB is refused: $tooLong")|||assertEquals(-32000, tooLong.errorCode(), "a file over 64 MB is refused: $tooLong")' $T2
mutate m18-write-cap 'assertEquals(-32602, refused.errorCode(), "a write stops at 8 MB: $refused")|||assertEquals(-32000, refused.errorCode(), "a write stops at 8 MB: $refused")' $T2
mutate m19-relative-cwd 'assertEquals("#!/bin/sh\n", relative.textValue("text"), "a relative cwd starts at the core'"'"'s cwd")|||assertEquals("", relative.textValue("text"), "a relative cwd starts at the core'"'"'s cwd")' $T2

# edit rules
mutate m20-as-was '                "b x\nd b e\n",|||                "b b c\nd b e\n",' $T3
mutate m21-twice-count 'assertEquals("edit 2 is in the file 2 times", twice.errorMessage())|||assertEquals("edit 1 is in the file 2 times", twice.errorMessage())' $T3B
mutate m22-overlap-msg 'assertEquals("edits 1 and 2 overlap", overlap.errorMessage())|||assertEquals("edits 2 and 3 overlap", overlap.errorMessage())' $T3B
mutate m23-overlapping-count '                "the old text is in the file 2 times",
                overlappingCount.errorMessage(),|||                "the old text is in the file 1 times",
                overlappingCount.errorMessage(),' $T3B
mutate m32-original-match 'assertEquals("edit 2 is not in the file", originalMatch.errorMessage())|||assertEquals("edit 2 is in the file 2 times", originalMatch.errorMessage())' $T3
mutate m33-pinned-pair '                |A b c|||                |A b C' $T3
mutate m24-absent-msg 'assertEquals("the old text is not in the file", absent.errorMessage())|||assertEquals("the old text is in the file", absent.errorMessage())' $T3B
mutate m25-empty-old-code 'assertEquals(-32602, emptyOld.errorCode())|||assertEquals(-32000, emptyOld.errorCode())' $T3B
mutate m26-no-edits-code 'assertEquals(-32602, noEdits.errorCode())|||assertEquals(-32000, noEdits.errorCode())' $T3B

# read lines and caps
mutate m27-part-lines 'assertEquals("2\n3\n", part.textValue("text"))|||assertEquals("2\n3\n4\n", part.textValue("text"))' $T4
mutate m28-empty-first 'assertEquals(1, empty.intValue("first"))|||assertEquals(2, empty.intValue("first"))' $T4
mutate m29-past-code 'assertEquals(-32602, past.errorCode(), "an offset past the end is refused: $past")|||assertEquals(-32000, past.errorCode(), "an offset past the end is refused: $past")' $T4
mutate m30-many-cap 'assertTrue(text.toByteArray().size <= (8 shl 20), "the capped text fits the 8 MB reply cap")|||assertTrue(text.toByteArray().size >= (8 shl 20), "the capped text fits the 8 MB reply cap")' $T4
mutate m31-onebig-kind 'assertEquals("invalid_params", oneLine.errorKind())|||assertEquals("io", oneLine.errorKind())' $T4
