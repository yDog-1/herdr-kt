package dev.herdr.sdk.conformance

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The event and status half of the pinned wire contract, observed through the isolated fixture.
 *
 * Assertions are taken from the listed class B rows, which need the SDK session to close. These
 * tests verify the pinned Core's wire behavior only; see `docs/inventory/kotlin-b-plan.md` for the
 * uncovered assertions per row.
 */
class PinnedCoreEventsContractTest {
    /** `tests/m3.rs::status_words_and_turns_are_kept_exactly_and_reset_on_exit`. */
    @Test
    fun statusWordsAndTurnsAreKeptExactlyAndResetOnExit() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val script =
                "r state=idle; w a; r state=working:app=fake:progress=40; w b; " +
                    "r state=done:msg=QWxsIGRvbmU=; w c; r state=working; w d; exit 3"
            val body = statusScript(core, script)
            val run = conn.callJson(1, "terminal.run", """{"argv":["sh","-c",${jsonQuoted(body)}]}""")
            val address = run.objectValue("result")!!.textValue("address")!!

            val idle = awaitRecord(conn, 2, address) { it.report()?.textValue("state") == "idle" }
            assertEquals(0, idle.intValue("turn"), "an idle report starts no turn: $idle")
            assertEquals(true, idle["reported"]!!.jsonPrimitive.boolean, "a program that reported says so: $idle")

            core.touch("a")
            val working = awaitRecord(conn, 3, address) { it.report()?.textValue("state") == "working" }
            assertEquals("fake", working.report()!!.textValue("app"))
            assertEquals(40, working.report()!!.intValue("progress"))

            core.touch("b")
            val done = awaitRecord(conn, 4, address) { it.report()?.textValue("state") == "done" }
            assertEquals("All done", done.report()!!.textValue("msg"), "msg is base64 on the wire: $done")
            assertEquals(1, done.intValue("turn"), "done ends the first turn: $done")
            assertFalse("app" in done.report()!!, "a report replaces its record completely: $done")

            core.touch("c")
            awaitRecord(conn, 5, address) { it.report()?.textValue("state") == "working" }
            core.touch("d")
            val finished = awaitRecord(conn, 6, address) { it.textValue("state") == "finished" }
            assertEquals("null", finished["status"]!!.jsonPrimitive.content, "exit resets the status: $finished")
            assertEquals(2, finished.intValue("turn"), "the second turn is kept: $finished")
            assertEquals(3, finished.intValue("exit_code"))
        }
    }

    /**
     * `tests/m3.rs::a_subscriber_that_falls_behind_gets_missed_and_a_snapshot`.
     *
     * The slow connection reads nothing while the flood runs, so its queue fills. Core answers with
     * `missed` and a fresh snapshot instead of the backlog. The upstream test keeps reading until it
     * sees the final `done` state either as an event or inside a later `missed` snapshot, because the
     * first snapshot Core builds may still describe the flood in progress.
     */
    @Test
    fun slowSubscriberGetsMissedAndAFreshSnapshot() {
        PinnedCoreFixture.start(mapOf("HC_HEARTBEAT_MS" to "100")).use { core ->
            val slow = core.connect()
            val snapshot = slow.callJson(1, "events.subscribe").objectValue("result")!!
            assertEquals(0, snapshot.arrayValue("terminals")!!.size, "a fresh session is empty: $snapshot")
            val snapshotSeq = snapshot.longValue("seq")!!

            val control = core.connect()
            val flood = "r state=working:progress=0; r state=working:progress=1"
            val loop = "i=0; while [ \$i -lt 3000 ]; do $flood; i=\$((i+1)); done"
            val body = statusScript(core, "$loop; r state=done; sleep 60")
            val run = control.callJson(1, "terminal.run", """{"argv":["sh","-c",${jsonQuoted(body)}]}""")
            val address = run.objectValue("result")!!.textValue("address")!!
            awaitRecord(control, 2, address) { it.report()?.textValue("state") == "done" }

            var lastSeq = snapshotSeq
            var missed: JsonObject? = null
            var doneSeq: Long? = null
            val caughtUpDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (doneSeq == null) {
                assertTrue(System.nanoTime() < caughtUpDeadline, "no final state after the flood within 30 s")
                val notice = slow.readJsonLine()
                val params = notice.objectValue("params")!!
                when (notice.textValue("method")) {
                    "event" -> {
                        lastSeq = params.longValue("seq")!!
                        if (params.textValue("terminal") == address &&
                            params.objectValue("data")?.textValue("state") == "done"
                        ) {
                            doneSeq = lastSeq
                        }
                    }

                    "missed" -> {
                        assertFalse("id" in notice, "notifications carry no ID: $notice")
                        missed = params
                        lastSeq = maxOf(lastSeq, params.longValue("seq")!!)
                        val done =
                            params.arrayValue("terminals")!!.map { it.jsonObject }.any {
                                it.textValue("address") == address && it.report()?.textValue("state") == "done"
                            }
                        if (done) doneSeq = lastSeq
                    }
                }
            }

            val missedSeq = assertNotNull(missed, "the fixture must not fall behind silently").longValue("seq")!!
            assertTrue(missedSeq > PLAIN_QUEUE, "only $PLAIN_QUEUE events fit before it is behind: $missedSeq")
            assertTrue(missedSeq >= lastSeq, "the snapshot cannot lag the events sent: $missedSeq < $lastSeq")

            val started = System.nanoTime()
            val beatDeadline = started + TimeUnit.SECONDS.toNanos(5)
            var beat: JsonObject? = null
            while (beat == null) {
                assertTrue(System.nanoTime() < beatDeadline, "no heartbeat within 5 s")
                val notice = slow.readJsonLine()
                if (notice.textValue("method") == "heartbeat") beat = notice.objectValue("params")!!
            }
            assertTrue(beat.longValue("seq")!! >= doneSeq!!, "the beat carries what the subscriber now knows")
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue(elapsedMs < 2_000, "HC_HEARTBEAT_MS=100 must beat within 2 s, took $elapsedMs ms")
        }
    }

    /** A record's `status` object, absent while it never reported and after its exit. */
    private fun JsonObject.report(): JsonObject? = this["status"] as? JsonObject

    /**
     * A shell script with `r <report>` to send OSC 7501 and `w <name>` to wait for a file in the
     * fixture tree, as the pinned `tests/common/mod.rs::script` helper does.
     */
    private fun statusScript(
        core: PinnedCoreFixture,
        body: String,
    ): String =
        """r(){ printf '\033]7501;%s\033\\' "${'$'}1"; }; """ +
            """w(){ while [ ! -e ${core.scratch}/${'$'}1 ]; do sleep 0.02; done; }; """ + body

    private companion object {
        /**
         * Core's internal plain-mode queue bound at pin `d214843`
         * (`crates/herdr-core/src/events.rs::PLAIN_QUEUE`), not a client rule. The client's rule is
         * that a snapshot arrives instead of a backlog; this only rules out a `missed` sent early.
         */
        const val PLAIN_QUEUE = 1024L
    }
}
