#!/usr/bin/env python3
"""Mutation check for EVENT-02: each new behavior's test must fail when that behavior is removed.

Run from the repository root inside the Nix shell so `./gradlew` resolves:

    nix develop --command python3 .audit/task-04-events/mutate-event-02.py

It backs up the two edited sources, applies one textual mutation at a time, runs
EventSubscriptionTerminationTest, reads the JUnit XML for the failing tests, restores the file, and
finally proves both files are byte-identical to the originals. A mutation that no test kills is a
gap in the tests, not a pass.
"""

import hashlib
import pathlib
import re
import subprocess
import sys

REPO = pathlib.Path(__file__).resolve().parents[2]
EVENTS = REPO / "src/commonMain/kotlin/dev/herdr/sdk/events/EventSubscription.kt"
SESSION = REPO / "src/commonMain/kotlin/dev/herdr/sdk/session/HerdrSession.kt"
RESULT = REPO / "build/test-results/jvmTest/TEST-dev.herdr.sdk.session.EventSubscriptionTerminationTest.xml"
TEST = "dev.herdr.sdk.session.EventSubscriptionTerminationTest"

MUTATIONS = [
    (
        "M1",
        SESSION,
        "                plainSubscriptionOwnsConnection = true\n",
        "",
        "a plain subscription no longer marks the connection",
    ),
    (
        "M2",
        SESSION,
        """            if (plainSubscriptionOwnsConnection) {
                throw PlainSubscriptionOwnsConnectionException(
                    "This plain-mode connection carries only event notifications after events.subscribe; " +
                        "Core ignores calls on it. Open a framed session for calls.",
                )
            }
""",
        "",
        "later calls are sent on a plain subscribed connection",
    ),
    (
        "M3",
        EVENTS,
        "    if (session.isClosed) {",
        "    if (false) {",
        "a session end is reported as a plain failure",
    ),
    (
        "M4",
        EVENTS,
        "throw SubscriptionEndedException(SubscriptionEnd.ClosedByCore(event.reason))",
        "throw SubscriptionEndedException(SubscriptionEnd.ClosedByCore(null))",
        "Core's close reason is dropped",
    ),
    (
        "M5",
        EVENTS,
        "        if (sessionClosed()) return\n        val action = closeAction ?: throw plainCloseUnsupported()",
        "        val action = closeAction ?: throw plainCloseUnsupported()",
        "close() rethrows after the session ended, in both modes",
    ),
    (
        "M6",
        SESSION,
        "Channel<JsonObject>(capacity = limits.maxQueuedNotifications)",
        "Channel<JsonObject>(capacity = 64)",
        "the public notification limit is ignored",
    ),
    (
        "M7",
        SESSION,
        "            if (plainSubscriptionOwnsConnection) {",
        "            if (plainSubscriptionOwnsConnection || phase == Phase.FRAMED) {",
        "framed subscriptions also take the plain refusal",
    ),
    (
        "M8",
        SESSION,
        "        if (payload.isEmpty()) return null",
        "        if (payload.isEmpty()) sessionFailure(\"Core sent an unreadable close reason\")",
        "an empty CLOSE is treated as unreadable instead of a close",
    ),
    (
        "M9",
        SESSION,
        "        notifications.close(cause)",
        "        while (notifications.tryReceive().isSuccess) Unit\n        notifications.close(cause)",
        "notifications buffered before the end are dropped",
    ),
    (
        "M11",
        EVENTS,
        "            val notification = decoder.decode(source.next())",
        """            val notification =
                try {
                    decoder.decode(source.next())
                } catch (failure: SessionException) {
                    throw SubscriptionEndedException(SubscriptionEnd.SessionEnded(failure), failure)
                }""",
        "a decoder failure is reported as an ending",
    ),
    (
        "M10",
        SESSION,
        "                failCallsDiscardedByPlainSubscription(response.id)",
        "                // mutation: leave the discarded in-flight calls to time out",
        "a call written before the plain subscribe reply is left to time out",
    ),
]


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def failing_tests():
    if not RESULT.exists():
        return []
    text = RESULT.read_text()
    return re.findall(r'<testcase name="([^"]+)"[^>]*>\s*<(?:failure|error)', text)


def main():
    originals = {path: path.read_text() for path in (EVENTS, SESSION)}
    digests = {path: digest(path) for path in originals}
    rows = []
    try:
        for name, path, old, new, effect in MUTATIONS:
            source = originals[path]
            if source.count(old) != 1:
                print(f"{name}\tANCHOR DRIFT\tthe source no longer holds this text exactly once", file=sys.stderr)
                return 2
            path.write_text(source.replace(old, new, 1))
            RESULT.unlink(missing_ok=True)
            run = subprocess.run(
                ["./gradlew", ":jvmTest", "--tests", TEST, "--console=plain"],
                cwd=REPO,
                capture_output=True,
                text=True,
                timeout=900,
            )
            path.write_text(source)
            killed = failing_tests()
            rows.append((name, effect, run.returncode, len(killed), ", ".join(killed) or "none"))
            print("\t".join(str(field) for field in rows[-1]), flush=True)
    finally:
        for path, text in originals.items():
            path.write_text(text)
    restored = all(digest(path) == digests[path] for path in originals)
    print(f"restored byte-identical\t{restored}")
    survived = [row[0] for row in rows if row[3] == 0]
    print(f"mutations\t{len(rows)}\tkilled\t{len(rows) - len(survived)}\tsurvived\t{','.join(survived) or 'none'}")
    return 0 if restored and not survived else 1


if __name__ == "__main__":
    sys.exit(main())
