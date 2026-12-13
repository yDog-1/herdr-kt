#!/usr/bin/env python3
"""One wrong expectation per key assertion: each must fail its named test at an assertion.

The subject is the pinned binary and cannot be changed, so a mutation is a wrong expectation in
the test file. A mutation that still passes means the test does not assert that behavior.
"""
import os
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = "/home/ydog-1/.local/share/ghq/github.com/yDog-1/herdr-kt.task-00-inventory"
SRC = os.path.join(ROOT, "src/jvmTest/kotlin/dev/herdr/sdk/conformance/PinnedCoreLifecycleEventsContractTest.kt")
PRISTINE = "/tmp/lifecycle-events-pristine.kt"
RESULTS = os.path.join(ROOT, "build/test-results/jvmCoreTest")
LOG = os.path.join(ROOT, ".audit/kotlin-b-lifecycle.mutations.log")
MUT_DIR = os.path.join(ROOT, ".audit/kotlin-b-lifecycle/mutations")
CLASS = "dev.herdr.sdk.conformance.PinnedCoreLifecycleEventsContractTest"
ENV = dict(os.environ)
ENV["HERDR_CORE_BIN"] = "/tmp/herdr-core-official-0123.V2SilE/herdr-core"
ENV["JAVA_HOME"] = "/nix/store/3wjagmg92qd8i4sn8qqgv74781iwgag7-openjdk-17.0.21.1+2/lib/openjdk"

KEPT = "keptProgramLossIsLostThenRestartedInPlace"
UNKEPT = "unkeptSignalDeathFinishesWithoutALoss"
KEEP = "keepEventsFollowTheRecord"
KEEPOFF = "keepOffFinishesALostTerminal"
SIZE = "sizeEventsFollowTheActiveViewer"
FG = "foregroundEventsMatchTheRecord"
TITLE = "titleEventsFollowTheProgramTitle"

# id, test, original text, mutated text, what the mutation wrongly claims
MUTATIONS = [
    ("m01", KEPT, 'assertEquals("lost", lost.textValue("type"), "a kept program\'s signal death is a loss', 'assertEquals("finished", lost.textValue("type"), "a kept program\'s signal death is a loss', "a lost kept terminal is finished"),
    ("m02", KEPT, 'assertEquals("signaled", end.textValue("reason"), "a signal is named as such', 'assertEquals("exited", end.textValue("reason"), "a signal is named as such', "a signal death is reported as exited"),
    ("m03", KEPT, 'assertTrue(end["exit_code"] is JsonNull', 'assertTrue(end["exit_code"] is JsonObject', "a signal carries an exit code"),
    ("m04", KEPT, 'assertEquals(15, end.intValue("signal"), "SIGTERM is signal 15', 'assertEquals(9, end.intValue("signal"), "SIGTERM is signal 15', "SIGTERM is signal 9"),
    ("m05", KEPT, 'assertTrue(end["finished_ms"] is JsonNull', 'assertTrue(end["finished_ms"] is JsonObject', "a lost kept terminal has finished"),
    ("m07", KEEPOFF, 'assertTrue(lostRecord["pid"] is JsonNull', 'assertTrue(lostRecord["pid"] is JsonObject', "the lost terminal keeps its pid"),
    ("m08", KEPT, 'assertEquals("restarted", restarted.textValue("type")', 'assertEquals("created", restarted.textValue("type")', "the replacement is a created terminal"),
    ("m09", KEPT, '                address,\n                replacement.textValue("address"),', '                "t99",\n                replacement.textValue("address"),', "the replacement is another terminal"),
    ("m10", KEPT, 'assertNotEquals(oldPid, newPid', 'assertEquals(oldPid, newPid', "the replacement reuses the pid"),
    ("m11", KEPT, 'assertTrue(replacement["reason"] is JsonNull', 'assertTrue(replacement["reason"] is JsonObject', "the replacement carries a reason"),
    ("m12", KEPT, 'assertEquals(true, replacement["keep"]!!.jsonPrimitive.boolean)', 'assertEquals(false, replacement["keep"]!!.jsonPrimitive.boolean)', "the replacement is not kept"),
    ("m13", KEPT, 'assertEquals("kept", replacement.textValue("name")', 'assertEquals("other", replacement.textValue("name")', "the replacement loses its name"),
    ("m14", KEPT, 'assertEquals(91, replacement.intValue("cols")', 'assertEquals(80, replacement.intValue("cols")', "the replacement loses its width"),
    ("m15", KEPT, 'assertEquals(29, replacement.intValue("rows")', 'assertEquals(24, replacement.intValue("rows")', "the replacement loses its height"),
    ("m16", KEPT, 'assertEquals(newPid, getRecord(control, address).intValue("pid"))', 'assertEquals(oldPid, getRecord(control, address).intValue("pid"))', "the record keeps the old pid"),
    ("m17", UNKEPT, 'assertEquals("finished", finished.textValue("type"), "only a kept terminal is lost', 'assertEquals("lost", finished.textValue("type"), "only a kept terminal is lost', "an unkept signal death is lost"),
    ("m18", UNKEPT, 'assertEquals("exited", end.textValue("reason"), "an unkept signal death ends the program', 'assertEquals("signaled", end.textValue("reason"), "an unkept signal death ends the program', "an unkept signal death is signaled"),
    ("m19", UNKEPT, 'assertEquals(15, end.intValue("signal"))', 'assertEquals(9, end.intValue("signal"))', "the unkept death carries signal 9"),
    ("m20", UNKEPT, 'assertTrue(end.intValue("finished_ms")!! > 0', 'assertTrue(end.intValue("finished_ms")!! == 0', "a finished program has no finish time"),
    ("m21", UNKEPT, '            assertEquals("finished", record.textValue("state"))\n            assertEquals("exited", record.textValue("reason"))', '            assertEquals("live", record.textValue("state"))\n            assertEquals("exited", record.textValue("reason"))', "the unkept record stays live"),
    ("m22", UNKEPT, '            assertEquals("finished", record.textValue("state"))\n            assertEquals("exited", record.textValue("reason"))', '            assertEquals("finished", record.textValue("state"))\n            assertEquals("signaled", record.textValue("reason"))', "the unkept record says signaled"),
    ("m23", KEEP, 'assertEquals("finished", finished.textValue("type"), "a kept exit is final', 'assertEquals("lost", finished.textValue("type"), "a kept exit is final', "a kept code exit is lost"),
    ("m24", KEEP, 'assertEquals("exited", end.textValue("reason"), "a nonzero exit is still an exit', 'assertEquals("signaled", end.textValue("reason"), "a nonzero exit is still an exit', "a code exit is signaled"),
    ("m25", KEEP, 'assertEquals(3, end.intValue("exit_code"))', 'assertEquals(4, end.intValue("exit_code"))', "the kept exit code is 4"),
    ("m26", KEEP, 'assertEquals(true, on["keep"]!!.jsonPrimitive.boolean', 'assertEquals(false, on["keep"]!!.jsonPrimitive.boolean', "the keep reply says false"),
    ("m27", KEEP, 'assertEquals("keep", onEvent.textValue("type"), "a keep change is an event', 'assertEquals("labels", onEvent.textValue("type"), "a keep change is an event', "a keep change is a labels fact"),
    ("m28", KEEP, 'assertEquals(true, onEvent.objectValue("data")!!["keep"]!!.jsonPrimitive.boolean)', 'assertEquals(false, onEvent.objectValue("data")!!["keep"]!!.jsonPrimitive.boolean)', "the keep event says false"),
    ("m29", KEEP, 'assertEquals(true, getRecord(control, address)["keep"]!!.jsonPrimitive.boolean)', 'assertEquals(false, getRecord(control, address)["keep"]!!.jsonPrimitive.boolean)', "the record keeps keep false"),
    ("m30", KEEP, 'assertEquals(false, offEvent.objectValue("data")!!["keep"]!!.jsonPrimitive.boolean)', 'assertEquals(true, offEvent.objectValue("data")!!["keep"]!!.jsonPrimitive.boolean)', "the keep-off event says true"),
    ("m31", KEEPOFF, 'assertEquals("lost", lost.textValue("type"), "losing the holder loses a kept program', 'assertEquals("finished", lost.textValue("type"), "losing the holder loses a kept program', "a holder loss is finished"),
    ("m32", KEEPOFF, 'assertEquals("holder_lost", lost.objectValue("data")!!.textValue("reason"))', 'assertEquals("signaled", lost.objectValue("data")!!.textValue("reason"))', "a holder loss names a signal"),
    ("m33", KEEPOFF, 'assertEquals("live", lostRecord.textValue("state")', 'assertEquals("finished", lostRecord.textValue("state")', "a holder loss finishes the record"),
    ("m34", KEEPOFF, 'assertEquals("finished", keepOff.textValue("state"), "keep off finishes a lost terminal', 'assertEquals("live", keepOff.textValue("state"), "keep off finishes a lost terminal', "keep off leaves it live"),
    ("m35", KEEPOFF, 'assertEquals("holder_lost", keepOff.textValue("reason"))', 'assertEquals("killed", keepOff.textValue("reason"))', "keep off names a kill"),
    ("m36", KEEPOFF, 'assertEquals("finished", closed.textValue("type"), "keep off ends the record', 'assertEquals("lost", closed.textValue("type"), "keep off ends the record', "keep off emits a loss"),
    ("m37", KEEPOFF, 'assertEquals("holder_lost", closed.objectValue("data")!!.textValue("reason"))', 'assertEquals("exited", closed.objectValue("data")!!.textValue("reason"))', "the closing fact says exited"),
    ("m38", KEEPOFF, '            assertEquals("finished", record.textValue("state"))\n            assertEquals("holder_lost", record.textValue("reason"))', '            assertEquals("live", record.textValue("state"))\n            assertEquals("holder_lost", record.textValue("reason"))', "the final record stays live"),
    ("m39", SIZE, 'assertEquals("size", attached.textValue("type"), "an active viewer sizes the terminal', 'assertEquals("labels", attached.textValue("type"), "an active viewer sizes the terminal', "an attach is not a size fact"),
    ("m40", SIZE, 'assertEquals(100, attached.objectValue("data")!!.intValue("cols"))', 'assertEquals(101, attached.objectValue("data")!!.intValue("cols"))', "the attach width is 101"),
    ("m41", SIZE, 'assertEquals(30, attached.objectValue("data")!!.intValue("rows"))', 'assertEquals(31, attached.objectValue("data")!!.intValue("rows"))', "the attach height is 31"),
    ("m42", SIZE, 'assertEquals("size", resized.textValue("type"), "a viewer resize is a size fact', 'assertEquals("labels", resized.textValue("type"), "a viewer resize is a size fact', "a resize is not a size fact"),
    ("m43", SIZE, 'assertEquals(90, resized.objectValue("data")!!.intValue("cols"))', 'assertEquals(100, resized.objectValue("data")!!.intValue("cols"))', "the resize width stays 100"),
    ("m44", SIZE, 'assertEquals(20, resized.objectValue("data")!!.intValue("rows"))', 'assertEquals(30, resized.objectValue("data")!!.intValue("rows"))', "the resize height stays 30"),
    ("m45", SIZE, 'assertEquals(90, record.intValue("cols"))', 'assertEquals(100, record.intValue("cols"))', "the record width stays 100"),
    ("m46", SIZE, 'assertEquals(20, record.intValue("rows"))', 'assertEquals(30, record.intValue("rows"))', "the record height stays 30"),
    ("m47", FG, 'assertEquals(listOf("sleep", "100"), event.arrayValue("argv")', 'assertEquals(listOf("sh", "-c"), event.arrayValue("argv")', "the foreground program is the shell"),
    ("m48", FG, '                folder.toRealPath().toString(),\n                Path.of(event.textValue("cwd")!!).toRealPath().toString(),', '                core.scratch.toRealPath().toString(),\n                Path.of(event.textValue("cwd")!!).toRealPath().toString(),', "the foreground folder is the launch folder"),
    ("m49", FG, 'assertTrue(event.intValue("pid")!! > 0', 'assertTrue(event.intValue("pid")!! < 0', "the foreground pid is negative"),
    ("m50", FG, 'assertTrue(event.textValue("name")!!.isNotEmpty())', 'assertTrue(event.textValue("name")!!.isEmpty())', "the foreground program has no name"),
    ("m51", FG, '                event,\n                getRecord(control, address).objectValue("foreground"),\n                "the record says the same",', '                event,\n                getRecord(control, address),\n                "the record says the same",', "the whole record equals the foreground fact"),
    ("m52", TITLE, 'assertEquals("spin 9", getRecord(control, address).textValue("title"), "the record says the same")', 'assertEquals("spin 8", getRecord(control, address).textValue("title"), "the record says the same")', "the record keeps the second title"),
    ("m53", TITLE, 'if (seen.textValue("type") == "title") title', 'if (seen.textValue("type") == "status") title', "title changes arrive as status events"),
    ("m55", FG, 'seen.objectValue("data")?.textValue("name") == "sleep"', 'seen.objectValue("data")?.textValue("name") == "sh"', "the foreground program is the waiting shell"),
]


def run_one(case):
    mid, test, old, new, claim = case
    text = open(PRISTINE, encoding="utf-8").read()
    if text.count(old) != 1:
        return mid, test, claim, "SKIPPED-NOT-UNIQUE", "count=%d" % text.count(old), ""
    open(SRC, "w", encoding="utf-8").write(text.replace(old, new))
    xml = os.path.join(RESULTS, "TEST-%s.xml" % CLASS)
    if os.path.exists(xml):
        os.remove(xml)
    proc = subprocess.run(
        ["./gradlew", "jvmCoreTest", "--tests", "%s.%s" % (CLASS, test), "--console=plain", "-q"],
        cwd=ROOT, env=ENV, capture_output=True, text=True,
    )
    log = proc.stdout + proc.stderr
    open(os.path.join(MUT_DIR, "%s.log" % mid), "w", encoding="utf-8").write(log)
    if not os.path.exists(xml):
        return mid, test, claim, "FAILS-AT-COMPILE", log.strip().splitlines()[-1][:300] if log.strip() else "no result", log
    root = ET.parse(xml).getroot()
    for tc in root.iter("testcase"):
        if tc.get("name") != test:
            continue
        failure = tc.find("failure")
        error = tc.find("error")
        if failure is not None:
            message = (failure.get("message") or failure.text or "").strip()
            return mid, test, claim, "FAILS-AT-ASSERTION", message[:300], log
        if error is not None:
            message = (error.get("message") or error.text or "").strip()
            return mid, test, claim, "FAILS-AT-ERROR", message[:300], log
        return mid, test, claim, "PASSES", "the wrong expectation passed", log
    return mid, test, claim, "DID-NOT-RUN", "no testcase for %s" % test, log


def main():
    shutil.copy2(SRC, PRISTINE)
    os.makedirs(MUT_DIR, exist_ok=True)
    only = sys.argv[1:] or None
    rows = ["mutation\ttest\tclaim\tresult\tevidence"]
    summary = {}
    try:
        for case in MUTATIONS:
            if only and case[0] not in only:
                continue
            mid, test, claim, result, evidence, _ = run_one(case)
            summary[mid] = result
            rows.append("%s\t%s\t%s\t%s\t%s" % (mid, test, claim, result, evidence.replace("\n", " ").replace("\t", " ")))
            print("%s %s %s | %s" % (mid, test, result, evidence[:120]), flush=True)
    finally:
        open(SRC, "w", encoding="utf-8").write(open(PRISTINE, encoding="utf-8").read())
    open(LOG, "w", encoding="utf-8").write("\n".join(rows) + "\n")
    bad = [k for k, v in summary.items() if v != "FAILS-AT-ASSERTION"]
    print("\nTOTAL %d, not assertion failures: %s" % (len(summary), bad or "none"))
    return 0 if summary and not bad else 1


if __name__ == "__main__":
    sys.exit(main())
