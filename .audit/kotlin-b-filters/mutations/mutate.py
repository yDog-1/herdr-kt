#!/usr/bin/env python3
"""One wrong expectation per key assertion: each must fail its named test at an assertion.

The subject is the pinned binary and cannot be changed, so a mutation is a wrong expectation in
the test file. A mutation that still passes means the test does not assert that behavior.
"""
import os
import re
import shutil
import subprocess
import sys

ROOT = "/home/ydog-1/.local/share/ghq/github.com/yDog-1/herdr-kt.task-00-inventory"
SRC = os.path.join(ROOT, "src/jvmTest/kotlin/dev/herdr/sdk/conformance/PinnedCoreEventsContractTest.kt")
PRISTINE = "/tmp/events-pristine.kt"
RESULTS = os.path.join(ROOT, "build/test-results/jvmCoreTest")
LOG = os.path.join(ROOT, ".audit/kotlin-b-filters.mutations.log")
MUT_DIR = os.path.join(ROOT, ".audit/kotlin-b-filters/mutations")
CLASS = "dev.herdr.sdk.conformance.PinnedCoreEventsContractTest"
ENV = dict(os.environ)
ENV["HERDR_CORE_BIN"] = "/tmp/herdr-core-official-0123.V2SilE/herdr-core"
ENV["JAVA_HOME"] = "/nix/store/3wjagmg92qd8i4sn8qqgv74781iwgag7-openjdk-17.0.21.1+2/lib/openjdk"

A = "documentSubscriberHearsTheNamesItNamed"
B = "documentsAreHeardUnlessATerminalIsSelected"
C = "namingDocumentsAsksForDocumentsAlone"
D = "filtersPickTerminalsByAddressOrLabel"
E = "childrenOfFiltersTerminalsAndNewlyMatchingRecordsArrive"

# id, test, original text, mutated text, what the mutation wrongly claims
MUTATIONS = [
    ("m01", A, 'base.longValue("seq")!! + 2,\n                exact.longValue("seq")',
     'base.longValue("seq")!! + 1,\n                exact.longValue("seq")', "app2 raised no sequence (claim it was never sent)"),
    ("m02", A, 'assertFalse("terminal" in exact', 'assertTrue("terminal" in exact', "a doc event names a terminal"),
    ("m03", A, 'assertEquals(1, exact.objectValue("data")!!.intValue("version"))',
     'assertEquals(2, exact.objectValue("data")!!.intValue("version"))', "the doc version is 2"),
    ("m04", A, '                "job.7",\n                dotted.objectValue("data")!!.textValue("name"),',
     '                "jobs",\n                dotted.objectValue("data")!!.textValue("name"),', "the prefix matches jobs"),
    ("m05", A, 'exact.longValue("seq")!! + 2,\n                dotted.longValue("seq")',
     'exact.longValue("seq")!! + 1,\n                dotted.longValue("seq")', "jobs raised no sequence"),
    ("m06", A, '                "job.",\n                emptyTail.objectValue("data")!!.textValue("name"),',
     '                "job.7",\n                emptyTail.objectValue("data")!!.textValue("name"),', "the empty tail delivers job.7"),
    ("m07", A, 'assertTrue(base["channel"] is JsonNull',
     'assertTrue(base["channel"] is JsonObject', "a plain subscription carries a channel object"),
    ("m08", A, 'assertEquals(0, base.arrayValue("terminals")!!.size, "documents alone ask for no terminal',
     'assertEquals(1, base.arrayValue("terminals")!!.size, "documents alone ask for no terminal', "documents alone snapshot a terminal"),
    ("m09", B, 'assertEquals(listOf(terminal), addresses(allBase)',
     'assertEquals(emptyList(), addresses(allBase)', "the unfiltered snapshot lists no terminal"),
    ("m10", B, 'assertEquals("labels", labels.textValue("type"), "a terminal selection excludes unnamed documents',
     'assertEquals("doc", labels.textValue("type"), "a terminal selection excludes unnamed documents', "a terminal selection still hears documents"),
    ("m11", B, 'selectedBase.longValue("seq")!! + 2,\n                labels.longValue("seq")',
     'selectedBase.longValue("seq")!! + 1,\n                labels.longValue("seq")', "the filtered document raised no sequence"),
    ("m12", B, 'assertEquals("doc", document.textValue("type"), "a named document is heard beside a terminal',
     'assertEquals("labels", document.textValue("type"), "a named document is heard beside a terminal', "a named document is not heard"),
    ("m13", B, 'assertEquals(bothBase.longValue("seq")!! + 2, second.longValue("seq"))',
     'assertEquals(bothBase.longValue("seq")!! + 3, second.longValue("seq"))', "the terminal fact is two steps behind"),
    ("m14", C, '                0,\n                base.arrayValue("terminals")!!.size,\n                "documents alone name no terminal, though one is live',
     '                1,\n                base.arrayValue("terminals")!!.size,\n                "documents alone name no terminal, though one is live', "docs-only snapshots the live terminal"),
    ("m15", C, 'base.longValue("seq")!! + 2,\n                document.longValue("seq")',
     'base.longValue("seq")!! + 1,\n                document.longValue("seq")', "the filtered terminal fact raised no sequence"),
    ("m16", C, 'assertEquals(listOf(terminal), addresses(bothBase)',
     'assertEquals(emptyList(), addresses(bothBase)', "naming both snapshots no terminal"),
    ("m17", C, 'assertEquals(bothBase.longValue("seq")!! + 2, labels.longValue("seq"))',
     'assertEquals(bothBase.longValue("seq")!! + 1, labels.longValue("seq"))', "the terminal fact came first"),
    ("m18", D, '                listOf(unlabelled),\n                addresses(addressBase),',
     '                listOf(labelled),\n                addresses(addressBase),', "an address filter snapshots another terminal"),
    ("m19", D, 'assertEquals(listOf(labelled), addresses(labelBase)',
     'assertEquals(emptyList(), addresses(labelBase)', "a label filter snapshots nothing"),
    ("m20", D, '                unlabelled,\n                addressEvent.textValue("terminal"),',
     '                labelled,\n                addressEvent.textValue("terminal"),', "an address filter hears another terminal"),
    ("m21", D, 'addressBase.longValue("seq")!! + 2,\n                addressEvent.longValue("seq")',
     'addressBase.longValue("seq")!! + 1,\n                addressEvent.longValue("seq")', "the other terminal raised no sequence"),
    ("m22", D, 'assertEquals(labelBase.longValue("seq")!! + 1, labelEvent.longValue("seq"))',
     'assertEquals(labelBase.longValue("seq")!! + 2, labelEvent.longValue("seq"))', "the label event came second"),
    ("m23", D, 'labelBase.longValue("seq")!! + 3,\n                later.longValue("seq")',
     'labelBase.longValue("seq")!! + 2,\n                later.longValue("seq")', "the unlabelled terminal's fact was not filtered"),
    ("m24", D, 'listOf(labelled),\n                addresses(bothLabels.subscribe',
     'emptyList(),\n                addresses(bothLabels.subscribe', "every named label need not match"),
    ("m25", D, 'assertEquals(-32000, unknown.errorCode()', 'assertEquals(-32602, unknown.errorCode()', "an unknown terminal is invalid params"),
    ("m26", D, 'assertEquals("not_found", unknown.errorKind())', 'assertEquals("invalid_params", unknown.errorKind())', "an unknown terminal is invalid_params"),
    ("m27", E, 'assertEquals(listOf(child), addresses(base)', 'assertEquals(listOf(parent), addresses(base)', "children_of snapshots the parent"),
    ("m28", E, 'assertEquals(child, fact.textValue("terminal")', 'assertEquals(parent, fact.textValue("terminal")', "the parent's fact is a child fact"),
    ("m29", E, 'assertEquals(base.longValue("seq")!! + 2, fact.longValue("seq"))',
     'assertEquals(base.longValue("seq")!! + 1, fact.longValue("seq"))', "the parent's fact raised no sequence"),
    ("m30", E, 'lateBase.longValue("seq")!! + 2,\n                arrived.longValue("seq")',
     'lateBase.longValue("seq")!! + 1,\n                arrived.longValue("seq")', "a label filter hears documents"),
    ("m31", E, 'lateBase.longValue("seq")!! + 3, left.longValue("seq")',
     'lateBase.longValue("seq")!! + 2, left.longValue("seq")', "the leaving event raised no sequence"),
    ("m32", E, '                    arrived.objectValue("data")!!.objectValue("record"),',
     '                    arrived.objectValue("data")!!.objectValue("rec"),', "a newly matching terminal carries no record"),
    ("m34", D, '                "labels",\n                addressEvent.textValue("type"),',
     '                "created",\n                addressEvent.textValue("type"),', "an address filter hears a create"),
    ("m35", D, 'assertEquals("labels", labelEvent.textValue("type"))',
     'assertEquals("foreground", labelEvent.textValue("type"))', "a label filter hears a foreground fact"),
    ("m36", D, 'assertEquals("labels", later.textValue("type"))',
     'assertEquals("doc", later.textValue("type"))', "a label filter hears a document"),
    ("m37", B, 'assertEquals("named", document.objectValue("data")!!.textValue("name"))',
     'assertEquals("app", document.objectValue("data")!!.textValue("name"))', "the document beside the terminal is another one"),
    ("m33", E, 'assertNull(left.objectValue("data")!!["record"]',
     'assertNotNull(left.objectValue("data")!!["record"]', "a terminal that leaves carries a record"),
]


def run(method):
    stale = os.path.join(RESULTS, "TEST-%s.xml" % CLASS)
    if os.path.exists(stale):
        os.remove(stale)
    proc = subprocess.run(
        ["./gradlew", "jvmCoreTest", "--tests", "%s.%s" % (CLASS, method)],
        cwd=ROOT, env=ENV, capture_output=True, text=True, timeout=600,
    )
    xml = os.path.join(RESULTS, "TEST-%s.xml" % CLASS)
    if not os.path.exists(xml):
        # A removed result file that never came back means compile or setup failed, not an assertion.
        return "BUILD-FAILED", proc.stdout[-4000:]
    text = open(xml).read()
    failures = re.findall(r'<testcase name="([^"]+)"[^>]*>\s*<failure[^>]*message="([^"]*)"', text)
    return failures, proc.stdout[-4000:]


def main():
    shutil.copy(SRC, PRISTINE)
    pristine = open(PRISTINE).read()
    os.makedirs(MUT_DIR, exist_ok=True)
    lines = ["mutation\ttest\tclaim\tresult\tevidence"]
    ok = True
    for mid, method, old, new, claim in MUTATIONS:
        count = pristine.count(old)
        if count != 1:
            print("%s SETUP: pattern appears %d times" % (mid, count))
            ok = False
            continue
        open(SRC, "w").write(pristine.replace(old, new))
        try:
            failures, out = run(method)
        finally:
            open(SRC, "w").write(pristine)
        log = os.path.join(MUT_DIR, "%s.log" % mid)
        open(log, "w").write(out)
        if failures == "BUILD-FAILED":
            lines.append("%s\t%s\t%s\tCOMPILE-OR-BUILD-FAILED\t%s" % (mid, method, claim, "see log"))
            print("%s BAD %s did not compile" % (mid, method))
            ok = False
            continue
        named = [f for f in (failures or []) if f[0] == method]
        if named:
            message = named[0][1][:160].replace("\n", " ")
            lines.append("%s\t%s\t%s\tFAILS-AT-ASSERTION\t%s" % (mid, method, claim, message))
            print("%s OK  %s -> %s" % (mid, method, message[:90]))
        else:
            lines.append("%s\t%s\t%s\tSTILL-PASSES\t%s" % (mid, method, claim, failures))
            print("%s BAD %s did not fail: %s" % (mid, method, failures))
            ok = False
    open(LOG, "w").write("\n".join(lines) + "\n")
    print("\n%d/%d mutations fail their named test" % (len([l for l in lines[1:] if "FAILS" in l]), len(MUTATIONS)))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
