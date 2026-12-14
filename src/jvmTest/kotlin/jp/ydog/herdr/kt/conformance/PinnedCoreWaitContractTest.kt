package jp.ydog.herdr.kt.conformance

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The `terminal.wait` half of the pinned wire contract, with the `terminal.interrupt` and
 * `terminal.keys` surfaces its rows use.
 *
 * Assertions are taken from the listed class B rows, which need the SDK session to close. This
 * class verifies the pinned Core's wire behavior only. See `docs/inventory/kotlin-b-plan.md` for the
 * assertions that stay open per row.
 *
 * No assertion is a wall-clock threshold. A wait that must end on a later fact runs on its own
 * connection, because two concurrent readers of one `connect` stream misroute their replies, and it
 * is joined only after the program is released. [REGISTRATION_GRACE_MILLIS] is the slot such a wait
 * gets to subscribe, as the pinned `tests/m5.rs` helper allows itself. Two waits do depend on that
 * slot: a flicker watched by a wait that subscribed too late is two `working` reports, and an output
 * match looked for after the text was printed never comes. Both are exactly the states the pinned
 * row arranges with its own pause. The status, exit, and not-started waits return the same facts
 * whether they subscribe before or after the release.
 */
class PinnedCoreWaitContractTest {
    /** `tests/m5.rs::wait_ends_when_work_stops_and_says_the_exact_word`. */
    @Test
    fun waitEndsWhenWorkStopsAndSaysTheExactWord() {
        PinnedCoreFixture.start(WAIT_ENV).use { core ->
            val drive = core.connect()
            val waiting = core.connect()
            val agent = runAgent(drive, core, "r state=working; w a; r state=done:msg=b2s=; sleep 100")
            awaitRecord(drive, nextId(), agent) { it.reportWord() == "working" }

            val pending = backgroundWait(waiting, """{"terminal":"$agent","timeout":10}""")
            Thread.sleep(REGISTRATION_GRACE_MILLIS)
            core.touch("a")
            val result = pending.await()

            assertTrue(result.isTrue("ended"), "the wait ended: $result")
            assertEquals("status", result.textValue("reason"), "a status change ends it: $result")
            assertEquals("done", result.textValue("status"), "the exact word is kept: $result")
            assertEquals(1, result.intValue("turn"), "done ended the first turn: $result")
            assertEquals(agent, result.textValue("terminal"))
        }
    }

    /** `tests/m5.rs::a_wait_on_what_is_not_working_returns_at_once_and_a_timeout_is_a_check_in`. */
    @Test
    fun waitOnWhatIsNotWorkingReturnsAtOnceAndATimeoutIsACheckIn() {
        PinnedCoreFixture.start(WAIT_ENV).use { core ->
            val drive = core.connect()
            val agent = runAgent(drive, core, "r state=done; w go; r state=working; sleep 100")
            awaitRecord(drive, nextId(), agent) { it.reportWord() == "done" }

            // Already stopped working: the reply is the answer, bounded only by the fixture's
            // deadline rather than by the timeout asked for.
            val stopped = wait(drive, """{"terminal":"$agent","timeout":5}""")
            assertTrue(stopped.isTrue("ended"), "it already stopped working: $stopped")
            assertEquals("status", stopped.textValue("reason"))
            assertEquals("done", stopped.textValue("status"))

            core.touch("go")
            awaitRecord(drive, nextId(), agent) { it.reportWord() == "working" }

            val checkedIn = wait(drive, """{"terminal":"$agent","timeout":0.5}""")
            assertFalse(checkedIn.isTrue("ended"), "a timeout is a check-in, not an end: $checkedIn")
            assertEquals("timeout", checkedIn.textValue("reason"))
            assertEquals("working", checkedIn.textValue("status"), "the current word comes with it: $checkedIn")
        }
    }

    /** `tests/m5.rs::an_error_ends_an_output_wait_too`. */
    @Test
    fun anErrorEndsAnOutputWaitToo() {
        PinnedCoreFixture.start(WAIT_ENV).use { core ->
            val drive = core.connect()
            val waiting = core.connect()
            val agent = runAgent(drive, core, "r state=working; w a; r state=error; sleep 100")
            awaitRecord(drive, nextId(), agent) { it.reportWord() == "working" }

            val pending = backgroundWait(waiting, """{"terminal":"$agent","output":"never printed","timeout":10}""")
            Thread.sleep(REGISTRATION_GRACE_MILLIS)
            core.touch("a")
            val result = pending.await()

            assertTrue(result.isTrue("ended"), "an error ends an output wait: $result")
            assertEquals("status", result.textValue("reason"))
            assertEquals("error", result.textValue("status"))
        }
    }

    /** `tests/m5.rs::a_quick_flicker_is_not_missed`. */
    @Test
    fun aQuickFlickerIsNotMissed() {
        PinnedCoreFixture.start(WAIT_ENV).use { core ->
            val drive = core.connect()
            val waiting = core.connect()
            val agent =
                runAgent(
                    drive,
                    core,
                    "r state=working; w a; r state=blocked:kind=permission; r state=working; sleep 100",
                )
            awaitRecord(drive, nextId(), agent) { it.reportWord() == "working" }

            val pending = backgroundWait(waiting, """{"terminal":"$agent","timeout":10}""")
            Thread.sleep(REGISTRATION_GRACE_MILLIS)
            core.touch("a")
            val result = pending.await()

            assertTrue(result.isTrue("ended"), "the flicker ended the wait: $result")
            assertEquals("blocked", result.textValue("status"), "blocked is read before working replaces it: $result")
            assertEquals("status", result.textValue("reason"))
        }
    }

    /** `tests/m5.rs::a_program_that_never_reports_status_is_working_until_it_exits`. */
    @Test
    fun aProgramThatNeverReportsStatusIsWorkingUntilItExits() {
        PinnedCoreFixture.start(WAIT_ENV).use { core ->
            val drive = core.connect()
            val agent = runAgent(drive, core, "w a; exit 4")
            assertFalse(record(drive, agent).isTrue("reported"), "this program never reports")

            val checkedIn = wait(drive, """{"terminal":"$agent","timeout":0.5}""")
            assertFalse(checkedIn.isTrue("ended"), "no status is not 'not working': $checkedIn")
            assertEquals("timeout", checkedIn.textValue("reason"))
            assertEquals(
                "null",
                checkedIn["status"]!!.jsonPrimitive.content,
                "a silent program reports no word: $checkedIn",
            )

            core.touch("a")
            awaitRecord(drive, nextId(), agent) { it.textValue("state") == "finished" }

            val ended = wait(drive, """{"terminal":"$agent","timeout":5}""")
            assertTrue(ended.isTrue("ended"))
            assertEquals("exit", ended.textValue("reason"))
            assertEquals(4, ended.intValue("exit_code"))
        }
    }

    /** `tests/m5.rs::a_working_program_that_exits_ends_the_wait_with_exit`. */
    @Test
    fun aWorkingProgramThatExitsEndsTheWaitWithExit() {
        PinnedCoreFixture.start(WAIT_ENV).use { core ->
            val drive = core.connect()
            val waiting = core.connect()
            val agent = runAgent(drive, core, "r state=working; w a; exit 4")
            awaitRecord(drive, nextId(), agent) { it.reportWord() == "working" }

            val pending = backgroundWait(waiting, """{"terminal":"$agent","timeout":10}""")
            Thread.sleep(REGISTRATION_GRACE_MILLIS)
            core.touch("a")
            val result = pending.await()

            assertTrue(result.isTrue("ended"), "the exit ended the wait: $result")
            assertEquals("exit", result.textValue("reason"))
            assertEquals(4, result.intValue("exit_code"))
            assertEquals(1, result.intValue("turn"))
        }
    }

    /** `tests/m5.rs::exits_and_output_end_waits`. */
    @Test
    fun exitsAndOutputEndWaits() {
        PinnedCoreFixture.start(WAIT_ENV).use { core ->
            val drive = core.connect()
            val waiting = core.connect()
            val agent =
                runAgent(
                    drive,
                    core,
                    "r state=working; echo READY-early; w b; r state=idle; w c; echo READY-now; w d; exit 4",
                )
            awaitReadText(drive, nextId(), agent, "READY-early")

            // Output printed before the wait started does not match it.
            val before = wait(drive, """{"terminal":"$agent","output":"READY","timeout":0.75}""")
            assertFalse(before.isTrue("ended"), "output from before the wait is not the answer: $before")
            assertEquals("timeout", before.textValue("reason"))
            assertEquals("working", before.textValue("status"))

            val matched = backgroundWait(waiting, """{"terminal":"$agent","output":"READY","timeout":10}""")
            Thread.sleep(REGISTRATION_GRACE_MILLIS)
            core.touch("b")
            awaitRecord(drive, nextId(), agent) { it.reportWord() == "idle" }
            // Idle is neither blocked nor errored, so an output wait is still waiting.
            core.touch("c")
            val after = matched.await()

            assertTrue(after.isTrue("ended"), "output printed after the wait ends it: $after")
            assertEquals("output", after.textValue("reason"))
            assertEquals("idle", after.textValue("status"), "the current word comes with it: $after")
            assertEquals(1, after.intValue("turn"))

            val toExit = backgroundWait(waiting, """{"terminal":"$agent","output":"never printed","timeout":10}""")
            core.touch("d")
            val exit = toExit.await()

            assertTrue(exit.isTrue("ended"), "an exit ends an output wait: $exit")
            assertEquals("exit", exit.textValue("reason"))
            assertEquals(4, exit.intValue("exit_code"))

            // Nothing can change any more: a wait on a finished terminal returns at once.
            val finished = wait(drive, """{"terminal":"$agent","timeout":5}""")
            assertTrue(finished.isTrue("ended"))
            assertEquals("exit", finished.textValue("reason"))
            assertEquals(4, finished.intValue("exit_code"))
        }
    }

    /** `tests/m5.rs::a_wait_after_send_catches_the_turn_even_if_it_already_ended`. */
    @Test
    fun aWaitAfterSendCatchesTheTurnEvenIfItAlreadyEnded() {
        PinnedCoreFixture.start(WAIT_ENV).use { core ->
            val drive = core.connect()
            val caller = runAgent(drive, core, "sleep 100")
            assertFalse(record(drive, caller).isTrue("reported"), "the caller never reports")
            val agent =
                runAgent(
                    drive,
                    core,
                    "stty -echo; r state=idle; while read -r l; do r state=working; r state=done; done",
                )
            awaitRecord(drive, nextId(), agent) { it.reportWord() == "idle" }

            val sent = drive.call("terminal.send", """{"terminal":"$agent","text":"go","caller":"$caller"}""")
            assertEquals(true, sent.result().isTrue("started"), "the program started working: $sent")
            awaitRecord(drive, nextId(), agent) { it.intValue("turn") == 1 }

            val result = wait(drive, """{"terminal":"$agent","caller":"$caller","timeout":5}""")
            assertTrue(result.isTrue("ended"), "the send's turn is already over: $result")
            assertEquals("done", result.textValue("status"))
            assertEquals(1, result.intValue("turn"), "the wait follows the send's turn: $result")

            // Still not working: asking again gets the same answer.
            val again = wait(drive, """{"terminal":"$agent","caller":"$caller","timeout":5}""")
            assertTrue(again.isTrue("ended"))
            assertEquals("done", again.textValue("status"))

            val againParams = """{"terminal":"$agent","text":"again","caller":"$caller","wait":true,"timeout":10}"""
            val waited = drive.call("terminal.send", againParams).result()
            assertEquals(true, waited.isTrue("started"))
            val waitAgain = assertNotNull(waited.objectValue("wait"), "send with wait carries the wait: $waited")
            assertEquals("done", waitAgain.textValue("status"), "the second turn ended the same way: $waited")
            assertEquals(2, waitAgain.intValue("turn"))
        }
    }

    /** `tests/m5.rs::a_retry_after_a_timeout_still_waits_for_the_sent_turn`. */
    @Test
    fun aRetryAfterATimeoutStillWaitsForTheSentTurn() {
        PinnedCoreFixture.start(WAIT_ENV).use { core ->
            val drive = core.connect()
            val caller = runAgent(drive, core, "sleep 100")
            val agent =
                runAgent(
                    drive,
                    core,
                    "stty -echo; r state=idle; read -r l; r state=working; w a; r state=done; " +
                        "r state=working; sleep 100",
                )
            awaitRecord(drive, nextId(), agent) { it.reportWord() == "idle" }

            val sent = drive.call("terminal.send", """{"terminal":"$agent","text":"task","caller":"$caller"}""")
            assertEquals(true, sent.result().isTrue("started"))

            val tooSoon = wait(drive, """{"terminal":"$agent","caller":"$caller","timeout":0.05}""")
            assertEquals("timeout", tooSoon.textValue("reason"), "the sent turn is still running: $tooSoon")

            core.touch("a")
            awaitRecord(drive, nextId(), agent) { it.intValue("turn") == 1 && it.reportWord() == "working" }

            // The turn the send started is still the one the retry waits for, even though a
            // newer turn is running now.
            val retried = wait(drive, """{"terminal":"$agent","caller":"$caller","timeout":5}""")
            assertTrue(retried.isTrue("ended"), "the retry still waits for the sent turn: $retried")
            assertEquals(1, retried.intValue("turn"))
        }
    }

    /** `tests/m5.rs::a_send_that_did_not_start_work_is_never_reported_finished`. */
    @Test
    fun aSendThatDidNotStartWorkIsNeverReportedFinished() {
        PinnedCoreFixture.start(WAIT_ENV).use { core ->
            val drive = core.connect()
            val waiting = core.connect()
            val caller = runAgent(drive, core, "sleep 100")
            val agent =
                runAgent(
                    drive,
                    core,
                    "stty -echo; r state=idle; read -r l; w go; r state=working; r state=done; sleep 100",
                )
            awaitRecord(drive, nextId(), agent) { it.reportWord() == "idle" }

            val taskParams = """{"terminal":"$agent","text":"task","caller":"$caller","wait":true,"timeout":10}"""
            val sent = drive.call("terminal.send", taskParams).result()
            assertEquals(false, sent.isTrue("started"), "it did not start working: $sent")
            val notStarted = assertNotNull(sent.objectValue("wait"), "send with wait carries the wait: $sent")
            assertFalse(notStarted.isTrue("ended"), "a send that did not start work is not finished: $notStarted")
            assertEquals("not_started", notStarted.textValue("reason"))
            assertEquals("idle", notStarted.textValue("status"))

            // Only slow: a plain wait still follows that send's turn instead of trusting "idle".
            val pending = backgroundWait(waiting, """{"terminal":"$agent","caller":"$caller","timeout":10}""")
            Thread.sleep(REGISTRATION_GRACE_MILLIS)
            core.touch("go")
            val result = pending.await()

            assertTrue(result.isTrue("ended"), "the sent turn ended: $result")
            assertEquals("done", result.textValue("status"))
            assertEquals(1, result.intValue("turn"))
        }
    }

    /** `tests/m4.rs::interrupt_reports_what_it_observed`. */
    @Test
    fun interruptReportsWhatItObserved() {
        PinnedCoreFixture.start(FOREGROUND_ENV).use { core ->
            val drive = core.connect()
            val stops =
                runAgent(
                    drive,
                    core,
                    "stty raw -echo; r state=working; dd bs=1 count=1 >/dev/null 2>&1; r state=idle; sleep 100",
                )
            val stubborn = runAgent(drive, core, "stty raw -echo; r state=working; sleep 100")
            val quits =
                runAgent(drive, core, "stty raw -echo; r state=working; dd bs=1 count=1 >/dev/null 2>&1; exit 0")
            listOf(stops, stubborn, quits).forEach { agent ->
                awaitRecord(drive, nextId(), agent) { it.reportWord() == "working" }
            }

            val stopped = interrupt(drive, stops, 1)
            assertEquals("stopped", stopped.textValue("outcome"))
            assertEquals("esc", stopped.textValue("key"), "a reporting program gets esc")
            assertEquals("still_working", interrupt(drive, stubborn, 1).textValue("outcome"))
            assertEquals("exited", interrupt(drive, quits, 1).textValue("outcome"))

            // No status reports: a shell that gets its terminal back has stopped its job.
            val shell = drive.call("terminal.run", """{"argv":["sh","-i"]}""").result().textValue("address")!!
            drive.call("terminal.send", """{"terminal":"$shell","text":"env --default-signal=INT sleep 100"}""")
            awaitRecord(drive, nextId(), shell) { record ->
                (record["foreground"] as? JsonObject)?.arrayValue("argv")?.map { it.jsonPrimitive.content } ==
                    listOf("sleep", "100")
            }
            val shellStop = interrupt(drive, shell, 2)
            assertEquals("stopped", shellStop.textValue("outcome"), "the shell got its job back: $shellStop")
            assertEquals("ctrl+c", shellStop.textValue("key"), "a silent program gets ctrl+c")

            val deaf = runAgent(drive, core, "trap '' INT; echo deaf; while :; do sleep 0.1; done")
            awaitReadText(drive, nextId(), deaf, "deaf")
            val deafStop = interrupt(drive, deaf, 1)
            assertEquals("unknown", deafStop.textValue("outcome"), "a silent program that keeps running: $deafStop")
            assertEquals("ctrl+c", deafStop.textValue("key"))

            val refused = drive.call("terminal.send", """{"terminal":"$quits","text":"x"}""")
            assertEquals(-32000, refused.errorCode())
            assertEquals("finished", refused.errorKind())
        }
    }

    /** `tests/m4.rs::keys_follow_the_programs_keyboard_modes`. */
    @Test
    fun keysFollowTheProgramsKeyboardModes() {
        PinnedCoreFixture.start(WAIT_ENV).use { core ->
            val drive = core.connect()
            val probe =
                runAgent(
                    drive,
                    core,
                    """stty raw -echo; printf '\033[?1hready\n'; """ +
                        """while c=${'$'}(dd bs=1 count=1 2>/dev/null | od -An -tx1) && [ -n "${'$'}c" ]; """ +
                        """do printf ' %s' ${'$'}c; done""",
                )
            awaitReadText(drive, nextId(), probe, "ready")

            // Application cursor keys are on, so up is ESC O A rather than ESC [ A.
            val pressed = drive.call("terminal.keys", """{"terminal":"$probe","keys":["up","ctrl+c","a","a","a"]}""")
            assertEquals(null, pressed["error"], "pressing named keys is accepted: $pressed")
            awaitReadText(drive, nextId(), probe, "1b 4f 41 03 61")

            val refused = drive.call("terminal.keys", """{"terminal":"$probe","keys":["hyper+q"]}""")
            assertEquals(-32602, refused.errorCode())
            assertEquals("invalid_params", refused.errorKind())
        }
    }

    /**
     * Extra wire evidence, promised by the committed `terminal.wait` schema rather than by one
     * pinned row: the two ways a wait is refused before it waits.
     */
    @Test
    fun waitRefusesWhatItCannotWatch() {
        PinnedCoreFixture.start(WAIT_ENV).use { core ->
            val drive = core.connect()
            val unknown = drive.call("terminal.wait", """{"terminal":"t99","timeout":1}""")
            assertEquals(-32000, unknown.errorCode())
            assertEquals("not_found", unknown.errorKind())

            val agent = runAgent(drive, core, "r state=idle; sleep 100")
            val negative = drive.call("terminal.wait", """{"terminal":"$agent","timeout":-1}""")
            assertEquals(-32602, negative.errorCode())
            assertEquals("invalid_params", negative.errorKind())

            val none = drive.call("terminal.wait", """{"timeout":1}""")
            assertEquals(-32602, none.errorCode())
            assertEquals("invalid_params", none.errorKind())
        }
    }

    private fun PinnedCoreFixture.Connection.call(
        method: String,
        params: String = "{}",
    ): JsonObject = callJson(nextId(), method, params)

    private fun wait(
        conn: PinnedCoreFixture.Connection,
        params: String,
    ): JsonObject = conn.call("terminal.wait", params).result()

    private fun record(
        conn: PinnedCoreFixture.Connection,
        terminal: String,
    ): JsonObject = conn.call("terminal.get", """{"terminal":"$terminal"}""").result()

    /**
     * Starts one wait on its own thread. [conn] must not be used again until the returned future is
     * awaited: one `connect` stream carries one reply at a time.
     */
    private fun backgroundWait(
        conn: PinnedCoreFixture.Connection,
        params: String,
    ): PendingWait {
        val id = nextId()
        val reply = CompletableFuture<JsonObject>()
        val thread =
            Thread {
                try {
                    reply.complete(conn.callJson(id, "terminal.wait", params))
                } catch (failure: Throwable) {
                    reply.completeExceptionally(failure)
                }
            }
        thread.isDaemon = true
        thread.start()
        return PendingWait(id, reply)
    }

    /** One wait running on its own connection, joined with [await]. */
    private inner class PendingWait(
        private val id: Int,
        private val reply: Future<JsonObject>,
    ) {
        fun await(): JsonObject =
            try {
                reply.get(30, TimeUnit.SECONDS).result()
            } catch (failure: Exception) {
                throw AssertionError("the background wait $id never answered", failure)
            }
    }

    private fun interrupt(
        conn: PinnedCoreFixture.Connection,
        terminal: String,
        seconds: Int,
    ): JsonObject = conn.call("terminal.interrupt", """{"terminal":"$terminal","timeout":$seconds}""").result()

    private fun runAgent(
        conn: PinnedCoreFixture.Connection,
        core: PinnedCoreFixture,
        body: String,
    ): String {
        val script = agentScript(core, body)
        val run = conn.call("terminal.run", """{"argv":["sh","-c",${jsonQuoted(script)}]}""")
        return run.result().textValue("address")!!
    }

    /**
     * A shell script with `r <report>` to send OSC 7501 and `w <name>` to wait for a file in the
     * fixture tree, as the pinned `tests/common/mod.rs::script` helper does.
     */
    private fun agentScript(
        core: PinnedCoreFixture,
        body: String,
    ): String =
        """r(){ printf '\033]7501;%s\033\\' "${'$'}1"; }; """ +
            """w(){ while [ ! -e ${core.scratch}/${'$'}1 ]; do sleep 0.02; done; }; """ + body

    /** A record's reported status word, or null while it never reported one. */
    private fun JsonObject.reportWord(): String? = (this["status"] as? JsonObject)?.textValue("state")

    private fun JsonObject.result(): JsonObject = assertNotNull(objectValue("result"), "no result in $this")

    private fun JsonObject.isTrue(name: String): Boolean = this[name]!!.jsonPrimitive.boolean

    private fun nextId(): Int = nextId++

    private var nextId = 1

    private companion object {
        /**
         * How long a background wait is given to subscribe before the program is released, as the
         * pinned `tests/m5.rs` helper's own pause does. It is a grace, not an assertion, but the
         * flicker and the output match need the subscription to land inside it: their subject is a
         * fact that is gone by the time a late subscriber looks.
         */
        const val REGISTRATION_GRACE_MILLIS = 300L

        /**
         * The intervals these rows depend on, pinned here rather than inherited. Settle and quiet
         * are off so an agent send is delivered at once, the started window is the rows' own
         * 1500 ms, and the foreground poll is pushed past every test's lifetime because its events
         * are not read here.
         */
        val WAIT_ENV =
            mapOf(
                "HC_SETTLE_MS" to "0",
                "HC_QUIET_MS" to "0",
                "HC_STARTED_MS" to "1500",
                "HC_FOREGROUND_MS" to "60000",
            )

        /**
         * The interrupt row's shell case needs a foreground sample, so it polls at 50 ms. Nothing
         * reads the foreground events the poll writes, and one test's lifetime bounds them.
         */
        val FOREGROUND_ENV = WAIT_ENV + ("HC_FOREGROUND_MS" to "50")
    }
}
