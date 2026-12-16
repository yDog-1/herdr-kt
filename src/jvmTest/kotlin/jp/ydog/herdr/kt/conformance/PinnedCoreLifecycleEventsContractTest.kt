package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.TitleEvent
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The `lost`, `restarted`, `keep`, `size`, `foreground`, and `title` event half of the pinned wire
 * contract, observed through the isolated fixture.
 *
 * Assertions are taken from the listed class B rows and the `schema/README.md` event table. These
 * tests verify the pinned Core's wire behavior only; see `docs/inventory/kotlin-b-plan.md` for the
 * uncovered assertions per row.
 */
class PinnedCoreLifecycleEventsContractTest {
    /**
     * `tests/keep.rs::signal_death_is_lost_only_when_kept` and
     * `tests/keep.rs::lost_kept_terminal_restarts_in_place_in_its_last_folder` (in place), with the
     * `restarted` payload of the `tests/reconnect.rs` row
     * `reconnect_completes_a_kept_replacement_whose_acknowledgement_was_lost`.
     */
    @Test
    fun keptProgramLossIsLostThenRestartedInPlace() {
        // A replacement is the configured shell, and the pinned row pins it too.
        PinnedCoreFixture.start(FOREGROUND_OFF + mapOf("SHELL" to "/bin/sh")).use { core ->
            val control = core.connect()
            val run =
                control.run(
                    """{"argv":["sleep","100"],"keep":true,"name":"kept","size":{"cols":91,"rows":29}}""",
                )
            val address = run.textValue("address")!!
            val oldPid = run.intValue("pid")!!
            val subscriber = core.connect()
            subscriber.subscribe("""{"terminal":"$address"}""")

            terminate(oldPid)

            val lost = subscriber.nextEventFor(address)
            assertEquals("lost", lost.textValue("type"), "a kept program's signal death is a loss: $lost")
            val end = lost.objectValue("data")!!
            assertEquals("signaled", end.textValue("reason"), "a signal is named as such: $lost")
            assertTrue(end["exit_code"] is JsonNull, "a signal carries no code: $lost")
            assertEquals(15, end.intValue("signal"), "SIGTERM is signal 15: $lost")
            assertTrue(end["finished_ms"] is JsonNull, "a lost kept terminal has not finished: $lost")

            val restarted = subscriber.nextEventFor(address)
            assertEquals("restarted", restarted.textValue("type"), "the replacement is a restart: $restarted")
            val replacement = restarted.objectValue("data")!!
            assertEquals(
                address,
                replacement.textValue("address"),
                "a restart replaces the record at its own address: $restarted",
            )
            val newPid = assertNotNull(replacement.intValue("pid"), "the replacement has a pid: $restarted")
            assertNotEquals(oldPid, newPid, "the restarted shell is a new program: $restarted")
            assertTrue(replacement["reason"] is JsonNull, "a live replacement has no reason: $restarted")
            assertEquals(true, replacement["keep"]!!.jsonPrimitive.boolean)
            assertEquals("kept", replacement.textValue("name"), "the replacement keeps its name: $restarted")
            assertEquals(91, replacement.intValue("cols"), "the replacement keeps its width: $restarted")
            assertEquals(29, replacement.intValue("rows"), "the replacement keeps its height: $restarted")
            assertEquals(newPid, getRecord(control, address).intValue("pid"))
        }
    }

    /** `tests/keep.rs::signal_death_is_lost_only_when_kept`, the terminal that was not kept. */
    @Test
    fun unkeptSignalDeathFinishesWithoutALoss() {
        PinnedCoreFixture.start(FOREGROUND_OFF).use { core ->
            val control = core.connect()
            val run = control.run("""{"argv":["sleep","100"]}""")
            val address = run.textValue("address")!!
            val subscriber = core.connect()
            subscriber.subscribe("""{"terminal":"$address"}""")

            terminate(run.intValue("pid")!!)

            // No filter is needed only because the 60 s foreground pin keeps that fact out of the read.
            val finished = subscriber.nextEvent()
            assertEquals(address, finished.textValue("terminal"))
            assertEquals("finished", finished.textValue("type"), "only a kept terminal is lost: $finished")
            val end = finished.objectValue("data")!!
            assertEquals("exited", end.textValue("reason"), "an unkept signal death ends the program: $finished")
            assertEquals(15, end.intValue("signal"))
            assertPositiveFinishTime(end)
            val record = getRecord(control, address)
            assertEquals("finished", record.textValue("state"))
            assertEquals("exited", record.textValue("reason"))
        }
    }

    @Test
    fun finishedEventAcceptsEpochMillisecondsBeyondIntRange() {
        val payload = """{"reason":"exited","exit_code":null,"signal":15,"finished_ms":1700000000000}"""
        assertPositiveFinishTime(Json.parseToJsonElement(payload).jsonObject)
    }

    /**
     * `tests/keep.rs::kept_terminals_close_only_on_exit_or_kill` for the kept exit and the `keep`
     * toggles. `schema/README.md` promises the `keep` event (`{keep}`), which no pinned row asserts
     * on its own.
     */
    @Test
    fun keepEventsFollowTheRecord() {
        PinnedCoreFixture.start(FOREGROUND_OFF).use { core ->
            val control = core.connect()
            val body = "w(){ while [ ! -e ${core.scratch}/go ]; do sleep 0.02; done; }; w; exit 3"
            val exiting = control.run("""{"argv":["sh","-c",${jsonQuoted(body)}],"keep":true}""")
            val exitingAddress = exiting.textValue("address")!!
            val exitSubscriber = core.connect()
            exitSubscriber.subscribe("""{"terminal":"$exitingAddress"}""")
            core.touch("go")
            val finished = exitSubscriber.nextEvent()
            assertEquals("finished", finished.textValue("type"), "a kept exit is final: $finished")
            val end = finished.objectValue("data")!!
            assertEquals("exited", end.textValue("reason"), "a nonzero exit is still an exit: $finished")
            assertEquals(3, end.intValue("exit_code"))

            val run = control.run("""{"argv":["sleep","100"]}""")
            val address = run.textValue("address")!!
            val subscriber = core.connect()
            subscriber.subscribe("""{"terminal":"$address"}""")

            val on = control.call("terminal.keep", """{"terminal":"$address","keep":true}""").result()
            assertEquals(true, on["keep"]!!.jsonPrimitive.boolean, "the reply carries the new value: $on")
            val onEvent = subscriber.nextEvent()
            assertEquals("keep", onEvent.textValue("type"), "a keep change is an event: $onEvent")
            assertEquals(true, onEvent.objectValue("data")!!["keep"]!!.jsonPrimitive.boolean)
            assertEquals(true, getRecord(control, address)["keep"]!!.jsonPrimitive.boolean)

            val off = control.call("terminal.keep", """{"terminal":"$address","keep":false}""").result()
            assertEquals(false, off["keep"]!!.jsonPrimitive.boolean)
            val offEvent = subscriber.nextEvent()
            assertEquals("keep", offEvent.textValue("type"))
            assertEquals(false, offEvent.objectValue("data")!!["keep"]!!.jsonPrimitive.boolean)
            assertEquals(false, getRecord(control, address)["keep"]!!.jsonPrimitive.boolean)
        }
    }

    /** `tests/keep.rs::keep_off_on_a_lost_terminal_reports_it_finished`. */
    @Test
    fun keepOffFinishesALostTerminal() {
        PinnedCoreFixture.start(FOREGROUND_OFF).use { core ->
            // A shell that cannot start keeps a lost terminal retrying instead of recovering.
            val config = Files.createDirectories(core.scratch.resolve("config/herdr-core"))
            Files.writeString(config.resolve("config.toml"), "shell = []\n")
            val control = core.connect()
            val run = control.run("""{"argv":["sleep","100"],"keep":true}""")
            val address = run.textValue("address")!!
            val subscriber = core.connect()
            subscriber.subscribe("""{"terminal":"$address"}""")

            val status = control.call("server.status").result()
            val holder = status.objectValue("holder")!!.intValue("pid")!!
            ProcessHandle
                .of(holder.toLong())
                .orElseThrow { AssertionError("the holder $holder is gone") }
                .destroyForcibly()
            val lost = subscriber.nextEvent()
            assertEquals("lost", lost.textValue("type"), "losing the holder loses a kept program: $lost")
            assertEquals("holder_lost", lost.objectValue("data")!!.textValue("reason"))
            val lostRecord = getRecord(control, address)
            assertEquals("live", lostRecord.textValue("state"), "keep off is what finishes it: $lostRecord")
            assertTrue(lostRecord["pid"] is JsonNull, "the dead program's pid is cleared: $lostRecord")

            val keepOff = control.call("terminal.keep", """{"terminal":"$address","keep":false}""").result()
            assertEquals("finished", keepOff.textValue("state"), "keep off finishes a lost terminal: $keepOff")
            assertEquals("holder_lost", keepOff.textValue("reason"))
            val keepOffEvent = subscriber.nextEvent()
            assertEquals("keep", keepOffEvent.textValue("type"))
            assertEquals(false, keepOffEvent.objectValue("data")!!["keep"]!!.jsonPrimitive.boolean)
            val closed = subscriber.nextEvent()
            assertEquals("finished", closed.textValue("type"), "keep off ends the record: $closed")
            assertEquals("holder_lost", closed.objectValue("data")!!.textValue("reason"))
            val record = getRecord(control, address)
            assertEquals("finished", record.textValue("state"))
            assertEquals("holder_lost", record.textValue("reason"))
        }
    }

    /**
     * `tests/m2.rs::size_follows_the_last_active_typing_viewer`, whose own assertion is the record
     * size. `schema/README.md` promises the `size` event (`{cols, rows}`) that carries the change.
     */
    @Test
    fun sizeEventsFollowTheActiveViewer() {
        PinnedCoreFixture.start(FOREGROUND_OFF).use { core ->
            val control = core.connect()
            val run = control.run("""{"argv":["sleep","100"],"size":{"cols":80,"rows":24}}""")
            val address = run.textValue("address")!!
            val subscriber = core.connect()
            subscriber.subscribe("""{"terminal":"$address"}""")

            val viewer = core.connect().also { it.callJson(1, "hello", """{"framed":true}""") }
            val attach =
                viewer.callFramed(2, "terminal.attach", """{"terminal":"$address","cols":100,"rows":30}""")
            val channel = attach.objectValue("result")!!.intValue("channel")!!
            val attached = subscriber.nextEvent()
            assertEquals("size", attached.textValue("type"), "an active viewer sizes the terminal: $attached")
            assertEquals(100, attached.objectValue("data")!!.intValue("cols"))
            assertEquals(30, attached.objectValue("data")!!.intValue("rows"))

            viewer.sendResize(channel, 90, 20)
            val resized = subscriber.nextEvent()
            assertEquals("size", resized.textValue("type"), "a viewer resize is a size fact: $resized")
            assertEquals(90, resized.objectValue("data")!!.intValue("cols"))
            assertEquals(20, resized.objectValue("data")!!.intValue("rows"))
            val record = getRecord(control, address)
            assertEquals(90, record.intValue("cols"))
            assertEquals(20, record.intValue("rows"))
        }
    }

    /** `tests/foreground.rs::what_runs_in_a_terminal_and_where_is_on_its_record_and_evented`. */
    @Test
    fun foregroundEventsMatchTheRecord() {
        // The pinned row pins its own poll too; the value is its `HC_FOREGROUND_MS`.
        PinnedCoreFixture.start(mapOf("HC_FOREGROUND_MS" to "50")).use { core ->
            val folder = Files.createDirectories(core.scratch.resolve("sub"))
            val control = core.connect()
            val body =
                "w(){ while [ ! -e ${core.scratch}/go ]; do sleep 0.02; done; }; " +
                    "w; cd $folder; exec sleep 100"
            val run = control.run("""{"argv":["sh","-c",${jsonQuoted(body)}]}""")
            val address = run.textValue("address")!!
            val subscriber = core.connect()
            subscriber.subscribe("""{"terminal":"$address"}""")
            core.touch("go")

            var event: JsonObject? = null
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (event == null) {
                assertTrue(System.nanoTime() < deadline, "no 'sleep' foreground event within 20 s")
                val seen = subscriber.nextEvent()
                if (seen.textValue("type") == "foreground" && seen.objectValue("data")?.textValue("name") == "sleep") {
                    event = seen.objectValue("data")!!
                }
            }
            assertEquals(listOf("sleep", "100"), event.arrayValue("argv")!!.map { it.jsonPrimitive.content })
            assertEquals(
                folder.toRealPath().toString(),
                Path.of(event.textValue("cwd")!!).toRealPath().toString(),
                "the foreground folder is where the program runs: $event",
            )
            assertTrue(event.intValue("pid")!! > 0, "the foreground program has a pid: $event")
            assertTrue(event.textValue("name")!!.isNotEmpty())
            assertEquals(
                event,
                getRecord(control, address).objectValue("foreground"),
                "the record says the same",
            )
        }
    }

    /** The public title assertion in `tests/m1.rs::title_changes_are_saved_shortly_after_not_right_away`. */
    @Test
    fun titleEventsFollowTheProgramTitle() {
        PinnedCoreFixture.start(FOREGROUND_OFF).use { core ->
            runBlocking {
                val control = HerdrSession.connect(core.connectTransport())
                val address =
                    try {
                        val subscriber = HerdrSession.connect(core.connectTransport())
                        try {
                            val events = Events.subscribe(subscriber)
                            val program =
                                "for i in 1 2 3 4 5 6 7 8 9; do printf '\\033]2;spin %s\\007' \$i; done; sleep 100"
                            val terminal =
                                TerminalRunRpc.run(control, argv = Optional.Value(listOf("sh", "-c", program))).address
                            withTimeout(20_000) {
                                do {
                                    val event = events.receive()
                                } while (event !is TitleEvent || event.terminal != terminal || event.title != "spin 9")
                            }
                            assertEquals(Optional.Value("spin 9"), TerminalGetRpc.get(control, terminal).title)
                            terminal
                        } finally {
                            subscriber.close()
                        }
                    } finally {
                        control.close()
                    }

                core.stopServer()
                val replacement = HerdrSession.connect(core.connectTransport())
                try {
                    val savedTitle = TerminalGetRpc.get(replacement, address).title
                    assertEquals(Optional.Value("spin 9"), savedTitle, "title after stop")
                } finally {
                    replacement.close()
                }
            }
        }
    }

    private fun assertPositiveFinishTime(end: JsonObject) {
        val finishedMs = assertNotNull(end.longValue("finished_ms"), "a finished program has a finish time: $end")
        assertTrue(finishedMs > 0L, "finished_ms must be positive, got $finishedMs: $end")
    }

    private fun PinnedCoreFixture.Connection.call(
        method: String,
        params: String = "{}",
    ): JsonObject = callJson(nextId++, method, params)

    private fun PinnedCoreFixture.Connection.subscribe(params: String): JsonObject {
        val reply = call("events.subscribe", params)
        return assertNotNull(reply.objectValue("result"), "events.subscribe was refused: $reply")
    }

    /** Reads the next `event` notification's params, skipping heartbeats and other notices. */
    private fun PinnedCoreFixture.Connection.nextEvent(): JsonObject {
        while (true) {
            val notice = readJsonLine()
            if (notice.textValue("method") == "event") return notice.objectValue("params")!!
        }
    }

    /** Reads events until one names [address], skipping heartbeats and other terminals' facts. */
    private fun PinnedCoreFixture.Connection.nextEventFor(address: String): JsonObject {
        while (true) {
            val event = nextEvent()
            if (event.textValue("terminal") == address) return event
        }
    }

    /** The whole record for [address]. */
    private fun getRecord(
        conn: PinnedCoreFixture.Connection,
        address: String,
    ): JsonObject = conn.call("terminal.get", """{"terminal":"$address"}""").result()

    private fun PinnedCoreFixture.Connection.run(params: String): JsonObject = call("terminal.run", params).result()

    private fun JsonObject.result(): JsonObject = assertNotNull(objectValue("result"), "no result in $this")

    /** Sends SIGTERM to [pid], as the pinned tests' `libc::kill` does. */
    private fun terminate(pid: Int) {
        ProcessHandle.of(pid.toLong()).orElseThrow { AssertionError("pid $pid is gone") }.destroy()
    }

    /** One id counter per test instance; ids only have to be unique within a connection. */
    private var nextId = 1

    private companion object {
        /**
         * The foreground poll writes a `foreground` event for every live terminal about twice a
         * second. Left unpinned, that fact would arrive ahead of the fact a test reads, so it is
         * pushed past every test's lifetime instead.
         */
        val FOREGROUND_OFF = mapOf("HC_FOREGROUND_MS" to "60000")
    }
}
