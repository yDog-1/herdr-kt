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
SRC = os.path.join(ROOT, "src/jvmTest/kotlin/dev/herdr/sdk/conformance/PinnedCoreWaitContractTest.kt")
PRISTINE = "/tmp/wait-contract-pristine.kt"
RESULTS = os.path.join(ROOT, "build/test-results/jvmCoreTest")
LOG = os.path.join(ROOT, ".audit/kotlin-b-wait.mutations.log")
MUT_DIR = os.path.join(ROOT, ".audit/kotlin-b-wait/mutations")
CLASS = "dev.herdr.sdk.conformance.PinnedCoreWaitContractTest"
ENV = dict(os.environ)
ENV["HERDR_CORE_BIN"] = "/tmp/herdr-core-official-0123.V2SilE/herdr-core"
ENV["JAVA_HOME"] = "/nix/store/3wjagmg92qd8i4sn8qqgv74781iwgag7-openjdk-17.0.21.1+2"

W1 = "waitEndsWhenWorkStopsAndSaysTheExactWord"
W2 = "waitOnWhatIsNotWorkingReturnsAtOnceAndATimeoutIsACheckIn"
W3 = "anErrorEndsAnOutputWaitToo"
W4 = "aQuickFlickerIsNotMissed"
W5 = "aProgramThatNeverReportsStatusIsWorkingUntilItExits"
W6 = "aWorkingProgramThatExitsEndsTheWaitWithExit"
W7 = "exitsAndOutputEndWaits"
W8 = "aWaitAfterSendCatchesTheTurnEvenIfItAlreadyEnded"
W9 = "aRetryAfterATimeoutStillWaitsForTheSentTurn"
W10 = "aSendThatDidNotStartWorkIsNeverReportedFinished"
IT = "interruptReportsWhatItObserved"
KY = "keysFollowTheProgramsKeyboardModes"
RF = "waitRefusesWhatItCannotWatch"

# id, test, original text, mutated text, what the mutation wrongly claims
MUTATIONS = [
    ("m01", W1, 'assertEquals("status", result.textValue("reason"), "a status change ends it', 'assertEquals("timeout", result.textValue("reason"), "a status change ends it', "a status change ends a wait as a timeout"),
    ("m02", W1, 'assertEquals("done", result.textValue("status"), "the exact word is kept', 'assertEquals("working", result.textValue("status"), "the exact word is kept', "the word is the one before the change"),
    ("m03", W1, 'assertEquals(1, result.intValue("turn"), "done ended the first turn', 'assertEquals(0, result.intValue("turn"), "done ended the first turn', "done ended no turn"),
    ("m04", W1, 'assertTrue(result.isTrue("ended"), "the wait ended: $result")', 'assertFalse(result.isTrue("ended"), "the wait ended: $result")', "the wait did not end"),
    ("m05", W1, 'assertEquals(agent, result.textValue("terminal"))', 'assertEquals("t99", result.textValue("terminal"))', "the wait is about another terminal"),

    ("m06", W2, 'assertTrue(stopped.isTrue("ended"), "it already stopped working', 'assertFalse(stopped.isTrue("ended"), "it already stopped working', "already not working does not end a wait"),
    ("m07", W2, 'assertEquals("done", stopped.textValue("status"))', 'assertEquals("working", stopped.textValue("status"))', "already not working reports working"),
    ("m08", W2, 'assertFalse(checkedIn.isTrue("ended"), "a timeout is a check-in', 'assertTrue(checkedIn.isTrue("ended"), "a timeout is a check-in', "a timeout ends the wait"),
    ("m09", W2, '            assertEquals("timeout", checkedIn.textValue("reason"))\n            assertEquals("working", checkedIn.textValue("status"), "the current word comes with it', '            assertEquals("status", checkedIn.textValue("reason"))\n            assertEquals("working", checkedIn.textValue("status"), "the current word comes with it', "a timeout is reported as a status end"),
    ("m10", W2, 'assertEquals("working", checkedIn.textValue("status"), "the current word comes with it', 'assertEquals("done", checkedIn.textValue("status"), "the current word comes with it', "the check-in carries the old word"),

    ("m11", W3, 'assertEquals("error", result.textValue("status"))', 'assertEquals("working", result.textValue("status"))', "an error is not the word that ended the wait"),
    ("m12", W3, 'assertTrue(result.isTrue("ended"), "an error ends an output wait', 'assertFalse(result.isTrue("ended"), "an error ends an output wait', "an error does not end an output wait"),

    ("m13", W4, 'assertEquals("blocked", result.textValue("status"), "blocked is read before working replaces it', 'assertEquals("working", result.textValue("status"), "blocked is read before working replaces it', "the flicker was missed"),

    ("m14", W5, 'assertFalse(checkedIn.isTrue("ended"), "no status is not', 'assertTrue(checkedIn.isTrue("ended"), "no status is not', "a silent program counts as stopped"),
    ("m15", W5, '                "null",\n                checkedIn["status"]!!.jsonPrimitive.content,', '                "working",\n                checkedIn["status"]!!.jsonPrimitive.content,', "a silent program reports a word"),
    ("m16", W5, 'assertEquals(4, ended.intValue("exit_code"))', 'assertEquals(0, ended.intValue("exit_code"))', "the exit code is 0"),
    ("m17", W5, 'assertEquals("exit", ended.textValue("reason"))', 'assertEquals("status", ended.textValue("reason"))', "the exit arrived as a status end"),

    ("m18", W6, 'assertEquals("exit", result.textValue("reason"))', 'assertEquals("status", result.textValue("reason"))', "an exit is reported as a status end"),
    ("m19", W6, 'assertEquals(4, result.intValue("exit_code"))', 'assertEquals(3, result.intValue("exit_code"))', "the exit code is 3"),
    ("m20", W6, 'assertEquals(4, result.intValue("exit_code"))\n            assertEquals(1, result.intValue("turn"))', 'assertEquals(4, result.intValue("exit_code"))\n            assertEquals(0, result.intValue("turn"))', "the exit ended no turn"),

    ("m21", W7, 'assertFalse(before.isTrue("ended"), "output from before the wait', 'assertTrue(before.isTrue("ended"), "output from before the wait', "output from before the wait matched it"),
    ("m22", W7, 'assertEquals("working", before.textValue("status"))', 'assertEquals("idle", before.textValue("status"))', "the waiting word is idle"),
    ("m23", W7, 'assertEquals("output", after.textValue("reason"))', 'assertEquals("status", after.textValue("reason"))', "output ended the wait as a status end"),
    ("m24", W7, 'assertEquals("idle", after.textValue("status"), "the current word comes with it', 'assertEquals("working", after.textValue("status"), "the current word comes with it', "the output reply carries the old word"),
    ("m25", W7, 'assertEquals(1, after.intValue("turn"))', 'assertEquals(0, after.intValue("turn"))', "the output wait saw no turn"),
    ("m26", W7, 'assertEquals("exit", exit.textValue("reason"))', 'assertEquals("output", exit.textValue("reason"))', "an exit ended the output wait as output"),
    ("m27", W7, 'assertEquals(4, exit.intValue("exit_code"))', 'assertEquals(0, exit.intValue("exit_code"))', "the exit code after the output wait is 0"),
    ("m28", W7, 'assertEquals("exit", finished.textValue("reason"))', 'assertEquals("status", finished.textValue("reason"))', "a finished terminal answers with a status end"),
    ("m29", W7, 'assertEquals(4, finished.intValue("exit_code"))', 'assertEquals(5, finished.intValue("exit_code"))', "the finished record carries another code"),

    ("m30", W8, 'assertTrue(result.isTrue("ended"), "the send\'s turn is already over: $result")\n            assertEquals("done", result.textValue("status"))', 'assertTrue(result.isTrue("ended"), "the send\'s turn is already over: $result")\n            assertEquals("idle", result.textValue("status"))', "the send turn ended idle"),
    ("m31", W8, 'assertEquals(1, result.intValue("turn"), "the wait follows the send', 'assertEquals(2, result.intValue("turn"), "the wait follows the send', "the wait follows a later turn"),
    ("m32", W8, 'assertEquals("done", again.textValue("status"))', 'assertEquals("working", again.textValue("status"))', "asking again waits instead of answering"),
    ("m33", W8, 'assertEquals("done", waitAgain.textValue("status"), "the second turn ended the same way', 'assertEquals("idle", waitAgain.textValue("status"), "the second turn ended the same way', "the send's own wait ended idle"),
    ("m34", W8, 'assertEquals(2, waitAgain.intValue("turn"))', 'assertEquals(1, waitAgain.intValue("turn"))', "the send's own wait is the earlier turn"),

    ("m35", W9, 'assertEquals("timeout", tooSoon.textValue("reason"), "the sent turn is still running', 'assertEquals("status", tooSoon.textValue("reason"), "the sent turn is still running', "the running turn answered as a status end"),
    ("m36", W9, 'assertTrue(retried.isTrue("ended"), "the retry still waits', 'assertFalse(retried.isTrue("ended"), "the retry still waits', "the retry never ends"),
    ("m37", W9, 'assertEquals(1, retried.intValue("turn"))', 'assertEquals(2, retried.intValue("turn"))', "the retry follows a newer turn"),

    ("m38", W10, 'assertEquals(false, sent.isTrue("started"), "it did not start working', 'assertEquals(true, sent.isTrue("started"), "it did not start working', "the program started working"),
    ("m39", W10, 'assertFalse(notStarted.isTrue("ended"), "a send that did not start work', 'assertTrue(notStarted.isTrue("ended"), "a send that did not start work', "a send that did not start work counts as finished"),
    ("m40", W10, 'assertEquals("not_started", notStarted.textValue("reason"))', 'assertEquals("status", notStarted.textValue("reason"))', "the refusal is a status end"),
    ("m41", W10, 'assertEquals("idle", notStarted.textValue("status"))', 'assertEquals("working", notStarted.textValue("status"))', "the refused send reports working"),
    ("m42", W10, 'assertTrue(result.isTrue("ended"), "the sent turn ended: $result")\n            assertEquals("done", result.textValue("status"))', 'assertTrue(result.isTrue("ended"), "the sent turn ended: $result")\n            assertEquals("idle", result.textValue("status"))', "the plain wait ended on the old word"),

    ("m43", IT, 'assertEquals("stopped", stopped.textValue("outcome"))', 'assertEquals("still_working", stopped.textValue("outcome"))', "esc did not stop the program"),
    ("m44", IT, 'assertEquals("esc", stopped.textValue("key"), "a reporting program gets esc")', 'assertEquals("ctrl+c", stopped.textValue("key"), "a reporting program gets esc")', "a reporting program gets ctrl+c"),
    ("m45", IT, 'assertEquals("still_working", interrupt(drive, stubborn, 1).textValue("outcome"))', 'assertEquals("stopped", interrupt(drive, stubborn, 1).textValue("outcome"))', "a stubborn program stopped"),
    ("m46", IT, 'assertEquals("exited", interrupt(drive, quits, 1).textValue("outcome"))', 'assertEquals("stopped", interrupt(drive, quits, 1).textValue("outcome"))', "a quitting program stopped"),
    ("m47", IT, 'assertEquals("stopped", shellStop.textValue("outcome"), "the shell got its job back', 'assertEquals("unknown", shellStop.textValue("outcome"), "the shell got its job back', "the shell never got its job back"),
    ("m48", IT, 'assertEquals("ctrl+c", shellStop.textValue("key"), "a silent program gets ctrl+c")', 'assertEquals("esc", shellStop.textValue("key"), "a silent program gets ctrl+c")', "a silent program gets esc"),
    ("m49", IT, 'assertEquals("unknown", deafStop.textValue("outcome"), "a silent program that keeps running', 'assertEquals("stopped", deafStop.textValue("outcome"), "a silent program that keeps running', "a silent program that keeps running stopped"),
    ("m50", IT, 'assertEquals(-32000, refused.errorCode())', 'assertEquals(-32602, refused.errorCode())', "a finished terminal is a params error"),
    ("m51", IT, 'assertEquals("finished", refused.errorKind())', 'assertEquals("unavailable", refused.errorKind())', "a finished terminal is unavailable"),

    ("m52", KY, 'awaitReadText(drive, nextId(), probe, "1b 4f 41 03 61")', 'awaitReadText(drive, nextId(), probe, "1b 5b 41 03 61")', "legacy cursor keys are sent in normal mode"),
    ("m53", KY, 'assertEquals(-32602, refused.errorCode())', 'assertEquals(-32000, refused.errorCode())', "an unknown key name is a terminal error"),
    ("m54", KY, 'assertEquals("invalid_params", refused.errorKind())', 'assertEquals("unavailable", refused.errorKind())', "an unknown key name is unavailable"),

    ("m55", RF, 'assertEquals("not_found", unknown.errorKind())', 'assertEquals("invalid_params", unknown.errorKind())', "an unknown terminal is a params error"),
    ("m56", RF, 'assertEquals(-32602, negative.errorCode())', 'assertEquals(-32000, negative.errorCode())', "a negative timeout is a terminal error"),
    ("m57", RF, 'assertEquals(-32602, none.errorCode())', 'assertEquals(-32000, none.errorCode())', "a wait with no target is a terminal error"),
    ("m58", W4, '            assertEquals("blocked", result.textValue("status"), "blocked is read before working replaces it: $result")\n            assertEquals("status", result.textValue("reason"))', '            assertEquals("blocked", result.textValue("status"), "blocked is read before working replaces it: $result")\n            assertEquals("timeout", result.textValue("reason"))', "the flicker ended as a timeout"),
    ("m59", W10, '            assertTrue(result.isTrue("ended"), "the sent turn ended: $result")\n            assertEquals("done", result.textValue("status"))\n            assertEquals(1, result.intValue("turn"))', '            assertTrue(result.isTrue("ended"), "the sent turn ended: $result")\n            assertEquals("done", result.textValue("status"))\n            assertEquals(2, result.intValue("turn"))', "the plain wait follows a later turn"),
    ("m60", RF, '            val none = drive.call("terminal.wait", """{"timeout":1}""")\n            assertEquals(-32602, none.errorCode())\n            assertEquals("invalid_params", none.errorKind())', '            val none = drive.call("terminal.wait", """{"timeout":1}""")\n            assertEquals(-32602, none.errorCode())\n            assertEquals("unavailable", none.errorKind())', "a wait with no target is unavailable"),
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
