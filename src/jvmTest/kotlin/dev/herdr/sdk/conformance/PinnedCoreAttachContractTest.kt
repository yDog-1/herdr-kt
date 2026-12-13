package dev.herdr.sdk.conformance

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The attach stream half of the pinned wire contract, observed through the isolated fixture.
 *
 * Assertions are taken from the listed class B rows and the frame rows in
 * `docs/inventory/wire-contract.md`. These tests verify the pinned Core's wire behavior only; each
 * row still needs the SDK session and stream layer before it closes. See
 * `docs/inventory/kotlin-b-plan.md` for the uncovered assertions per row.
 */
class PinnedCoreAttachContractTest {
    /** `tests/m0.rs` attach framing and `tests/m2.rs::viewers_learn_when_the_program_ends`, plain half. */
    @Test
    fun plainAttachNeedsFramedMode() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val address = run(conn, 1, """{"argv":["sleep","60"]}""")

            val reply = conn.callJson(2, "terminal.attach", attachParams(address, 80, 24))
            assertEquals(-32000, reply.errorCode())
            assertEquals("needs_framed", reply.errorKind())
        }
    }

    /** `tests/m2.rs::first_paint_then_live_bytes_and_typing`. */
    @Test
    fun attachStreamsFirstPaintThenLiveBytesAndTyping() {
        PinnedCoreFixture.start().use { core ->
            val conn = framedConnection(core)
            val program = "echo first; while read l; do echo got-\$l; done"
            val address = runFramed(conn, 2, """{"argv":["sh","-c","$program"]}""")

            val attach = conn.callFramed(3, "terminal.attach", attachParams(address, 80, 24))
            val result = attach.objectValue("result")!!
            val channel = result.intValue("channel")!!
            assertTrue(channel > 0, "an attach stream gets its own channel: $result")
            assertEquals(true, result["automatic_input"]!!.jsonPrimitive.boolean)
            assertFalse(
                result["resize_notifications"]!!.jsonPrimitive.boolean,
                "an active viewer needs no resize notices",
            )
            val record = result.objectValue("terminal")!!
            assertEquals(address, record.textValue("address"))
            assertEquals(80, record.intValue("cols"))
            assertEquals("live", record.textValue("state"))

            val stream = Stream(conn, channel)
            stream.awaitData("first")
            assertTrue(
                stream.firstData!!.contains("\u001b[!p"),
                "the first frame is the grid paint: ${stream.firstData}",
            )
            assertEquals(PinnedCoreFixture.DATA, stream.kinds.first(), "paint arrives as DATA on the stream channel")

            conn.sendData(channel, "hello\r".toByteArray())
            stream.awaitData("got-hello")
            assertTrue(stream.kinds.all { it == PinnedCoreFixture.DATA }, "stream stays DATA: ${stream.kinds}")
        }
    }

    /** `tests/m2.rs::viewers_learn_when_the_program_ends`, close half. */
    @Test
    fun viewerLearnsWhenTheProgramEnds() {
        PinnedCoreFixture.start().use { core ->
            val conn = framedConnection(core)
            val address = runFramed(conn, 2, """{"argv":["sh","-c","read x; exit 7"]}""")
            val attach = conn.callFramed(3, "terminal.attach", attachParams(address, 80, 24))
            val stream = Stream(conn, attach.objectValue("result")!!.intValue("channel")!!)

            conn.sendData(stream.channel, "\r".toByteArray())
            val close = stream.awaitClose()
            assertTrue(close.payload.isNotEmpty(), "a finished terminal closes with a reason")
            val reason = assertNotNull(stream.closeReason, "CLOSE payload: ${close.payload}")
            assertEquals("exited", reason.textValue("reason"))
            assertEquals(7, reason.intValue("exit_code"))
            assertEquals("null", reason["signal"]!!.jsonPrimitive.content)
            assertTrue(reason.longValue("finished_ms")!! > 0)

            val finished = conn.callFramed(4, "terminal.attach", attachParams(address, 80, 24))
            assertEquals(-32000, finished.errorCode())
            assertEquals("finished", finished.errorKind())
        }
    }

    /** `docs/inventory/wire-contract.md`: viewer CLOSE detaches, core answers an empty CLOSE. */
    @Test
    fun detachAnswersWithAnEmptyClose() {
        PinnedCoreFixture.start().use { core ->
            val conn = framedConnection(core)
            val address = runFramed(conn, 2, """{"argv":["sleep","60"]}""")

            val attach = conn.callFramed(3, "terminal.attach", attachParams(address, 80, 24))
            val channel = attach.objectValue("result")!!.intValue("channel")!!
            assertEquals(80 to 24, sizeOf(getFramed(conn, 4, address)))

            val stream = Stream(conn, channel)
            conn.sendClose(channel)
            val close = stream.awaitClose()
            assertTrue(close.payload.isEmpty(), "a detach answer carries no reason: ${close.payload}")
            assertNull(stream.closeReason)

            val after = getFramed(conn, 5, address)
            assertEquals("live", after.textValue("state"), "a detached viewer leaves the terminal running")
            assertEquals(200, after.intValue("cols"), "no viewer leads the size after a detach")

            val again = conn.callFramed(6, "terminal.attach", attachParams(address, 80, 24))
            assertTrue(again.objectValue("result")!!.intValue("channel")!! > 0)
            assertEquals(80, getFramed(conn, 7, address).intValue("cols"), "the new viewer leads again")
        }
    }

    /** `tests/m2.rs::an_observer_keeps_the_size_a_terminal_started_with`. */
    @Test
    fun observerKeepsTheSizeTheTerminalStartedWith() {
        PinnedCoreFixture.start().use { core ->
            val conn = framedConnection(core)
            val address = runFramed(conn, 2, """{"argv":["sleep","60"],"size":{"cols":73,"rows":19}}""")
            assertEquals(73 to 19, sizeOf(getFramed(conn, 3, address)))

            val watch = ""","observe":true,"resize_notifications":true"""
            val attach = conn.callFramed(4, "terminal.attach", attachParams(address, 40, 10, watch))
            val result = attach.objectValue("result")!!
            assertEquals(true, result["resize_notifications"]!!.jsonPrimitive.boolean)
            assertEquals(73, result.objectValue("terminal")!!.intValue("cols"), "the reply keeps the terminal size")

            val stream = Stream(conn, result.intValue("channel")!!)
            val paint = stream.awaitKind(PinnedCoreFixture.DATA)
            assertEquals(PinnedCoreFixture.RESIZE, stream.kinds.first(), "an observer is told the size first")
            assertEquals(73 to 19, frameSize(stream.frames.first()))
            assertTrue(
                paint.payload.decodeToString().contains("\u001b[!p"),
                "then it gets the grid paint: ${paint.payload.decodeToString()}",
            )
            assertEquals(73 to 19, sizeOf(getFramed(conn, 5, address)), "attaching to watch changes nothing")

            conn.sendClose(stream.channel)
            stream.awaitClose()
            assertEquals(73 to 19, sizeOf(getFramed(conn, 6, address)), "an observer never led the size")
        }
    }

    /** `tests/m2.rs::observers_receive_the_terminal_grid_and_a_repaint_when_it_changes`, resize half. */
    @Test
    fun activeViewerTakesSizeAndObserverSeesTheResize() {
        PinnedCoreFixture.start().use { core ->
            val control = core.connect()
            val address = run(control, 1, """{"argv":["sleep","60"],"size":{"cols":73,"rows":19}}""")

            val observerConn = framedConnection(core)
            val attach =
                observerConn.callFramed(
                    2,
                    "terminal.attach",
                    attachParams(address, 40, 10, ""","observe":true,"resize_notifications":true"""),
                )
            val stream = Stream(observerConn, attach.objectValue("result")!!.intValue("channel")!!)
            stream.awaitKind(PinnedCoreFixture.DATA)
            assertEquals(73 to 19, frameSize(stream.frames.first()), "the observer starts from the terminal size")
            var mark = stream.kinds.size

            val activeConn = framedConnection(core)
            val active = activeConn.callFramed(2, "terminal.attach", attachParams(address, 100, 30))
            val activeStream = Stream(activeConn, active.objectValue("result")!!.intValue("channel")!!)
            assertEquals(100 to 30, awaitSize(control, 2, address, 100, 30), "an active viewer leads the size")

            val grown = stream.awaitKind(PinnedCoreFixture.RESIZE)
            assertEquals(100 to 30, frameSize(grown))
            assertTrue(
                stream.kinds.subList(mark, stream.kinds.lastIndex).none { it == PinnedCoreFixture.DATA },
                "the RESIZE precedes the repaint: ${stream.kinds}",
            )
            stream.awaitKind(PinnedCoreFixture.DATA)
            mark = stream.kinds.size

            activeConn.sendResize(activeStream.channel, 120, 40)
            assertEquals(120 to 40, awaitSize(control, 3, address, 120, 40), "a viewer RESIZE reaches the terminal")
            val notice = stream.awaitKind(PinnedCoreFixture.RESIZE)
            assertEquals(120 to 40, frameSize(notice))
            assertTrue(
                stream.kinds.subList(mark, stream.kinds.lastIndex).none { it == PinnedCoreFixture.DATA },
                "the RESIZE precedes the repaint: ${stream.kinds}",
            )
            stream.awaitKind(PinnedCoreFixture.DATA)

            activeConn.sendClose(activeStream.channel)
            assertTrue(activeStream.awaitClose().payload.isEmpty())
            assertEquals("live", get(control, 4, address).textValue("state"))
        }
    }

    /** `tests/m2.rs::a_stalled_viewer_blocks_nobody_and_catches_up_with_a_repaint`. */
    @Test
    fun stalledViewerStaysWithinItsCreditWindow() {
        PinnedCoreFixture.start().use { core ->
            val control = core.connect()
            val flood = "head -c 8000000 /dev/zero | tr '\\\\0' x; echo; echo DONE; sleep 60"
            val address = run(control, 1, """{"argv":["sh","-c","$flood"]}""")

            val stalledConn = framedConnection(core)
            val attach = stalledConn.callFramed(2, "terminal.attach", attachParams(address, 80, 24))
            val stalled = Stream(stalledConn, attach.objectValue("result")!!.intValue("channel")!!)
            stalled.credit = false

            val liveConn = framedConnection(core)
            val liveAttach =
                liveConn.callFramed(2, "terminal.attach", attachParams(address, 80, 24, ""","observe":true"""))
            val live = Stream(liveConn, liveAttach.objectValue("result")!!.intValue("channel")!!)

            live.awaitData("DONE", SLOW_MILLIS)
            val drainDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SLOW_MILLIS)
            var quiet = 0
            while (quiet < 3) {
                check(System.nanoTime() < drainDeadline) {
                    "the stalled stream never went quiet: ${stalled.bytes} bytes"
                }
                if (stalled.readWithin(QUIET_MILLIS) == null) quiet++ else quiet = 0
            }
            assertTrue(stalled.bytes > 0, "the stream started")
            assertTrue(stalled.bytes <= WINDOW, "sent ${stalled.bytes} bytes past the $WINDOW credit window")
            assertFalse(stalled.data.contains("DONE"), "the stalled viewer is still behind its credit")

            val started = System.nanoTime()
            val status = stalledConn.callFramed(3, "server.status")
            val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue(status.objectValue("result")!!.intValue("pid")!! > 0, "channel 0 still answers")
            assertTrue(elapsedMillis < 1_000, "a stalled stream never blocks channel 0: $elapsedMillis ms")

            stalledConn.sendCredit(stalled.channel, 64 * 1024 * 1024)
            stalled.awaitData("DONE", SLOW_MILLIS)
            assertTrue(stalled.bytes > WINDOW, "credit restarted the stream")
            assertTrue(
                stalled.bytes < 6 * 1024 * 1024,
                "not the whole 8 MB backlog: ${stalled.bytes} bytes delivered",
            )
        }
    }

    /** A reading view over one attach channel: DATA, RESIZE, and CLOSE, with the bytes it saw. */
    private class Stream(
        private val conn: PinnedCoreFixture.Connection,
        val channel: Int,
    ) {
        val data = StringBuilder()
        val frames = mutableListOf<PinnedCoreFixture.Frame>()
        var bytes = 0
        var credit = true
        var firstData: String? = null
        var closePayload: ByteArray? = null
        var closeReason: JsonObject? = null

        val kinds: List<Int> get() = frames.map { it.kind }

        /** Reads the next frame on this channel, keeping frames of other channels stashed. */
        fun readWithin(millis: Long) = conn.readFrameWhere(millis) { it.channel == channel }?.also { record(it) }

        fun awaitData(
            needle: String,
            millis: Long = DEFAULT_MILLIS,
        ) {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
            while (!data.contains(needle)) {
                val left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                check(left > 0) { "no '$needle' in $bytes bytes on channel $channel: $data" }
                readWithin(left)
            }
        }

        fun awaitKind(
            kind: Int,
            millis: Long = DEFAULT_MILLIS,
        ): PinnedCoreFixture.Frame {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
            while (true) {
                val left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                check(left > 0) { "no kind $kind on channel $channel within $millis ms; saw $kinds" }
                val frame = readWithin(left) ?: continue
                if (frame.kind == kind) return frame
            }
        }

        fun awaitClose(millis: Long = DEFAULT_MILLIS) = awaitKind(PinnedCoreFixture.CLOSE, millis)

        private fun record(frame: PinnedCoreFixture.Frame) {
            if (frame.channel != channel) return
            frames += frame
            when (frame.kind) {
                PinnedCoreFixture.DATA -> {
                    bytes += frame.payload.size
                    val text = frame.payload.decodeToString()
                    if (firstData == null) firstData = text
                    data.append(text)
                    if (credit) conn.sendCredit(channel, frame.payload.size)
                }

                PinnedCoreFixture.CLOSE -> {
                    closePayload = frame.payload
                    if (frame.payload.isNotEmpty()) {
                        closeReason = Json.parseToJsonElement(frame.payload.decodeToString()).jsonObject
                    }
                }
            }
        }
    }

    private fun framedConnection(core: PinnedCoreFixture): PinnedCoreFixture.Connection =
        core.connect().also { it.callJson(1, "hello", """{"framed":true}""") }

    private fun run(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        params: String,
    ): String = conn.callJson(id, "terminal.run", params).objectValue("result")!!.textValue("address")!!

    private fun runFramed(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        params: String,
    ): String = conn.callFramed(id, "terminal.run", params).objectValue("result")!!.textValue("address")!!

    private fun get(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        address: String,
    ): JsonObject = conn.callJson(id, "terminal.get", terminalParams(address)).objectValue("result")!!

    private fun getFramed(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        address: String,
    ): JsonObject = conn.callFramed(id, "terminal.get", terminalParams(address)).objectValue("result")!!

    private fun awaitSize(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        address: String,
        cols: Int,
        rows: Int,
        millis: Long = DEFAULT_MILLIS,
    ): Pair<Int, Int> {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
        var last: Pair<Int, Int>? = null
        while (System.nanoTime() < deadline) {
            last = sizeOf(get(conn, id, address))
            if (last == cols to rows) return last
            Thread.sleep(50)
        }
        throw AssertionError("$address stayed $last, wanted ${cols to rows}")
    }

    private fun terminalParams(address: String): String = """{"terminal":"$address"}"""

    private fun attachParams(
        address: String,
        cols: Int,
        rows: Int,
        extra: String = "",
    ): String = """{"terminal":"$address","cols":$cols,"rows":$rows$extra}"""

    private fun sizeOf(record: JsonObject): Pair<Int, Int> = record.intValue("cols")!! to record.intValue("rows")!!

    private fun frameSize(frame: PinnedCoreFixture.Frame): Pair<Int, Int> {
        val payload = ByteBuffer.wrap(frame.payload).order(ByteOrder.LITTLE_ENDIAN)
        return payload.short.toInt() to payload.short.toInt()
    }

    private companion object {
        /** Core's per-stream starting credit, `wire::WINDOW`. */
        const val WINDOW = 256 * 1024
        const val DEFAULT_MILLIS = 5_000L
        const val SLOW_MILLIS = 15_000L
        const val QUIET_MILLIS = 400L
        const val POLL_MILLIS = 100L
    }
}
