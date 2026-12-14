package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Display
import jp.ydog.herdr.kt.rpc.generated.InitialSize
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerRestartRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.readTextUntil
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private class M2RecordingTransport(
    private val delegate: ByteStreamTransport,
) : ByteStreamTransport {
    private val incoming = ByteArrayOutputStream()
    private val outgoing = ByteArrayOutputStream()

    @Volatile private var recording = false

    fun beginFrames() {
        recording = true
    }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val count = delegate.read(destination, offset, length)
        if (recording && count > 0) synchronized(incoming) { incoming.write(destination, offset, count) }
        return count
    }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val count = delegate.write(source, offset, length)
        if (recording && count > 0) synchronized(outgoing) { outgoing.write(source, offset, count) }
        return count
    }

    override fun close() = delegate.close()

    fun dataBytes(channel: UInt): Long = total(incoming, channel, 0)

    fun creditBytes(channel: UInt): Long = total(outgoing, channel, 1)

    private fun total(
        bytes: ByteArrayOutputStream,
        channel: UInt,
        kind: Int,
    ): Long =
        synchronized(bytes) {
            val buffer = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
            var total = 0L
            while (buffer.remaining() >= 9) {
                val frameChannel = buffer.int.toUInt()
                val frameKind = buffer.get().toInt() and 255
                val length = buffer.int
                check(length >= 0)
                if (length > buffer.remaining()) break
                if (frameChannel == channel && frameKind == kind) {
                    total +=
                        if (kind == 0) {
                            length.toLong()
                        } else {
                            check(length == 4)
                            buffer.getInt(buffer.position()).toLong() and 0xffffffffL
                        }
                }
                buffer.position(buffer.position() + length)
            }
            total
        }
}

class PinnedCoreOfficialM2ProofTest {
    @Test
    fun lateViewerSeesModeAcrossRestartAndOfflineDisable() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(40_000) {
                    val fifo = makeFifo(core.scratch.resolve("release"))
                    val firstTransport = LocalProcessTransport.start(core.transportConfig())
                    val first = HerdrSession.connect(firstTransport, framed = true)
                    val terminal: String
                    try {
                        val script =
                            "printf '\\033[?9001h'; echo asked; " +
                                "read -r x < '$fifo'; printf '\\033[?9001l'; echo released; " +
                                "touch '${core.scratch}/released'; read -r x"
                        terminal = run(first, script)
                        awaitText(first, terminal, "asked")
                        assertMode(attach(first, terminal, 80u, 24u).readTextUntil("asked"), 'h')
                        assertTrue(ServerRestartRpc.restart(first).stopped)
                        firstTransport.awaitExit()
                    } finally {
                        first.close()
                    }
                    val secondTransport = LocalProcessTransport.start(core.transportConfig())
                    val second = HerdrSession.connect(secondTransport, framed = true)
                    try {
                        assertMode(attach(second, terminal, 80u, 24u).readTextUntil("asked"), 'h')
                        val pid = ServerStatusRpc.status(second).pid.toLong()
                        val process = ProcessHandle.of(pid).orElseThrow()
                        assertTrue(process.destroyForcibly())
                        process.onExit().get(8, TimeUnit.SECONDS)
                        secondTransport.awaitExit()
                    } finally {
                        second.close()
                    }
                    releaseFifo(fifo)
                    while (!Files.exists(core.scratch.resolve("released"))) delay(10)
                    val third = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                    try {
                        awaitText(third, terminal, "released")
                        assertMode(attach(third, terminal, 80u, 24u).readTextUntil("released"), 'l')
                    } finally {
                        third.close()
                    }
                }
            }
        }
    }

    @Test
    fun queryRepliesReachProgramWhileQueriesStayOffViewerStream() =
        withCore { session ->
            val probe =
                "stty raw -echo min 0 time 2; printf READY; " +
                    "dd bs=1 count=1 of=/dev/null 2>/dev/null; " + queryProbe()
            val terminal = run(session, probe)
            val viewer = attach(session, terminal, 100u, 30u, display = Display(bg = OptionalNullable.Value("#ffffff")))
            viewer.readTextUntil("READY")
            viewer.write("x".encodeToByteArray())
            val output = viewer.readTextUntil("|END|")
            assertFalse(output.contains("\u001b[c"), "DA1 query reached viewer: $output")
            assertFalse(output.contains("]11;?"), "color query reached viewer: $output")
            assertContains(output, "|reply:")
            val reply = output.substringAfter("|reply:").substringBefore("|END|")
            assertEquals(1, Regex(hex("\u001b[?62;22c")).findAll(reply).count())
            assertEquals(1, Regex(hex("ffff/ffff/ffff")).findAll(reply).count())

            val headless = run(session, "stty raw -echo min 0 time 2; " + queryProbe())
            awaitText(session, headless, "|END|")
            val headlessText = TerminalReadRpc.read(session, headless).text
            assertContains(headlessText, hex("2828/2c2c/3434"))
        }

    @Test
    fun displayFactsNotifyIdleProgramAndRetainForegroundAcrossLeadership() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val start = makeFifo(core.scratch.resolve("start-facts"))
                    val query = makeFifo(core.scratch.resolve("query-facts"))
                    val replies = core.scratch.resolve("replies")
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val session = HerdrSession.connect(transport, framed = true)
                    try {
                        val script =
                            """
                            read -r x < '$start'
                            stty raw -echo
                            (read -r x < '$query'; printf '\033]10;?\007\033]11;?\007\033[?996n') &
                            printf '\033[?2031hREADY'
                            cat > '$replies'
                            """.trimIndent()
                        val terminal = run(session, script)
                        val display =
                            Display(
                                fg = OptionalNullable.Value("#eeeeee"),
                                bg = OptionalNullable.Value("#000000"),
                                cell = OptionalNullable.Value(listOf(9u, 18u)),
                            )
                        val viewer = attach(session, terminal, 80u, 24u, display = display)
                        releaseFifo(start)
                        viewer.readTextUntil("READY")
                        viewer.displayFacts(
                            Display(fg = OptionalNullable.Value("#010203"), bg = OptionalNullable.Value("#ffffff")),
                        )
                        val light = "\u001b[?997;2n"
                        val dark = "\u001b[?997;1n"
                        awaitFile(replies, light)
                        viewer.displayFacts(Display(bg = OptionalNullable.Value("#000000")))
                        awaitFile(replies, light + dark)
                        viewer.displayFacts(Display(bg = OptionalNullable.Value("#000000")))
                        viewer.displayFacts(Display())
                        TerminalGetRpc.get(session, terminal)
                        attach(session, terminal, 80u, 24u, display = Display(fg = OptionalNullable.Value("#abcdef")))
                        viewer.focus(true)
                        TerminalGetRpc.get(session, terminal)
                        releaseFifo(query)
                        val expected =
                            light + dark + dark + dark +
                                "\u001b]10;rgb:0101/0202/0303\u0007" +
                                "\u001b]11;rgb:0000/0000/0000\u0007" + dark
                        awaitFile(replies, expected)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    @Test
    fun resizeDoesNotInjectInputIntoProgram() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val fifo = makeFifo(core.scratch.resolve("resize-gate"))
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val session = HerdrSession.connect(transport, framed = true)
                    try {
                        val script =
                            """
                            stty raw -echo min 0 time 2; printf '\033[?2048h|ready|'
                            read -r x < '$fifo'; r=''
                            for i in 1 2 3 4 5; do r="${'$'}r${'$'}(dd bs=256 count=1 2>/dev/null)"; done
                            printf '|got:%s|END|' "${'$'}(printf '%s' "${'$'}r" | od -An -tx1 | tr -d ' \n')"
                            read -r x
                            """.trimIndent()
                        val terminal = run(session, script)
                        val stream = attach(session, terminal, 80u, 24u)
                        stream.readTextUntil("|ready|")
                        stream.resize(90u, 20u)
                        awaitSize(session, terminal, 90u, 20u)
                        stream.write("z".encodeToByteArray())
                        releaseFifo(fifo)
                        val output = stream.readTextUntil("|END|")
                        assertContains(output, "|got:")
                        assertEquals("7a", output.substringAfter("|got:").substringBefore("|END|"))
                    } finally {
                        session.close()
                    }
                }
            }
        }

    @Test
    fun observerAttachAndDetachKeepInitialSize() =
        withCore { session ->
            val terminal =
                TerminalRunRpc
                    .run(
                        session,
                        argv = Optional.Value(listOf("sh", "-c", "read -r line")),
                        size = OptionalNullable.Value(InitialSize(cols = 73u, rows = 19u)),
                    ).address
            val observer = attach(session, terminal, 40u, 10u, observe = true)
            assertEquals(73u.toUShort() to 19u.toUShort(), size(session, terminal))
            observer.close()
            assertEquals(73u.toUShort() to 19u.toUShort(), size(session, terminal))
        }

    @Test
    fun displayFactsDoNotTakeSizeLeadership() =
        withCore { session ->
            val terminal = run(session, "read -r line")
            val a = attach(session, terminal, 100u, 30u)
            val b = attach(session, terminal, 80u, 24u)
            b.write("x".encodeToByteArray())
            awaitSize(session, terminal, 80u, 24u)
            a.displayFacts(Display(bg = OptionalNullable.Value("#ffffff")))
            assertEquals(80u.toUShort() to 24u.toUShort(), size(session, terminal))
            a.focus(true)
            awaitSize(session, terminal, 100u, 30u)
        }

    @Test
    fun observerReceivesResizeBeforeEachRepaint() =
        withCore { session ->
            val terminal = run(session, "echo retained; read -r line")
            awaitText(session, terminal, "retained")
            val observer = attach(session, terminal, 40u, 10u, observe = true, resizeNotifications = true)
            assertResizeThenData(observer, 200u, 120u)
            val active = attach(session, terminal, 60u, 20u)
            awaitSize(session, terminal, 60u, 20u)
            assertResizeThenData(observer, 60u, 20u)
            active.resize(100u, 30u)
            awaitSize(session, terminal, 100u, 30u)
            assertResizeThenData(observer, 100u, 30u)
            active.close()
            awaitSize(session, terminal, 200u, 120u)
            assertResizeThenData(observer, 200u, 120u)
        }

    @Test
    fun stalledViewerKeepsRpcResponsiveAndCatchesUpWithinCreditBound() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(40_000) {
                    val gate = makeFifo(core.scratch.resolve("flood-gate"))
                    val transport = M2RecordingTransport(LocalProcessTransport.start(core.transportConfig()))
                    val session = HerdrSession.connect(transport, framed = true)
                    transport.beginFrames()
                    try {
                        val script =
                            "read -r x < '$gate'; " +
                                "head -c 8000000 /dev/zero | tr '\\0' x; printf '|DONE|'; read -r x"
                        val terminal = run(session, script)
                        val stalled = attach(session, terminal, 80u, 24u)
                        val live = attach(session, terminal, 80u, 24u, observe = true)
                        releaseFifo(gate)
                        live.readTextUntil("|DONE|")
                        assertTrue(withTimeout(1_500) { ServerStatusRpc.status(session).pid } > 0u)
                        withTimeout(8_000) {
                            while (transport.dataBytes(stalled.channel) < 256 * 1024) delay(20)
                        }
                        withTimeoutOrNull(300) {
                            while (true) {
                                val sent = transport.dataBytes(stalled.channel)
                                assertTrue(sent <= 256 * 1024, "Core sent $sent bytes without credit")
                                assertEquals(0L, transport.creditBytes(stalled.channel))
                                delay(20)
                            }
                        }
                        val received = bytesUntil(stalled, "|DONE|")
                        assertTrue(received > 256 * 1024, "consuming data must replenish the initial window")
                        assertEquals(received.toLong(), transport.creditBytes(stalled.channel))
                        assertTrue(received < 6 * 1024 * 1024, "delivered $received bytes before catch-up")
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    @Test
    fun legacyObserverGetsLiveDataButNoUnsolicitedResizePaint() =
        withCore { session ->
            val terminal = run(session, "echo retained; read -r line; echo got-\$line; read -r line")
            awaitText(session, terminal, "retained")
            val observer = attach(session, terminal, 40u, 10u, observe = true)
            observer.readTextUntil("retained")
            withTimeoutOrNull(250) {
                while (true) {
                    check(observer.receive() !is ChannelEvent.Closed) { "observer closed before resize" }
                }
            }
            val active = attach(session, terminal, 60u, 20u)
            awaitSize(session, terminal, 60u, 20u)
            assertEquals(null, withTimeoutOrNull(300) { observer.receive() }, "legacy observer received a resize paint")
            active.write("hello\r".encodeToByteArray())
            assertContains(observer.readTextUntil("got-hello"), "got-hello")
        }

    @Test
    fun sdkViewerRelaysInputAndOutputAtItsSize() =
        withCore { session ->
            val terminal = run(session, "echo inner-ready; while read -r l; do echo inner-got-\$l; done")
            val stream = attach(session, terminal, 90u, 25u)
            assertContains(stream.readTextUntil("inner-ready"), "inner-ready")
            awaitSize(session, terminal, 90u, 25u)
            stream.write("abc\r".encodeToByteArray())
            assertContains(stream.readTextUntil("inner-got-abc"), "inner-got-abc")
            stream.close()
            assertEquals("live", TerminalGetRpc.get(session, terminal).state)
            awaitSize(session, terminal, 200u, 120u)
        }

    @Test
    fun firstPaintThenTypingAndLiveOutput() =
        withCore { session ->
            val terminal = run(session, "echo first; while read -r l; do echo got-\$l; done")
            withTimeout(8_000) {
                while (!TerminalReadRpc.read(session, terminal).text.contains("first")) delay(20)
            }
            val stream = attach(session, terminal, 80u, 24u)
            assertContains(stream.readTextUntil("first"), "first")
            stream.write("hello\r".encodeToByteArray())
            assertContains(stream.readTextUntil("got-hello"), "got-hello")
        }

    @Test
    fun sizeChangeDeliversWinchToTheProgram() =
        withCore { session ->
            val terminal = run(session, "trap 'stty size' WINCH; echo READY; while read -r line; do :; done")
            awaitText(session, terminal, "READY")
            assertEquals(200u.toUShort() to 120u.toUShort(), size(session, terminal))
            val viewer = attach(session, terminal, 100u, 30u)
            awaitSize(session, terminal, 100u, 30u)
            viewer.write("\r".encodeToByteArray())
            assertContains(viewer.readTextUntil("30 100"), "30 100")
        }

    @Test
    fun focusResizeAndObserverPreserveLeadership() =
        withCore { session ->
            val terminal = run(session, "read -r line")
            val a = attach(session, terminal, 100u, 30u)
            awaitSize(session, terminal, 100u, 30u)
            val b = attach(session, terminal, 80u, 24u)
            awaitSize(session, terminal, 80u, 24u)
            a.focus(true)
            awaitSize(session, terminal, 100u, 30u)
            val observer = attach(session, terminal, 50u, 10u, observe = true)
            assertEquals(100u.toUShort() to 30u.toUShort(), size(session, terminal))
            b.resize(90u, 20u)
            awaitSize(session, terminal, 90u, 20u)
            a.close()
            b.close()
            awaitSize(session, terminal, 200u, 120u)
            observer.close()
        }

    @Test
    fun finishedViewerReceivesExitAndCannotReattach() =
        withCore { session ->
            val terminal = run(session, "read -r x; exit 7")
            val stream = attach(session, terminal, 80u, 24u)
            stream.write("\r".encodeToByteArray())
            val closed =
                withTimeout(8_000) {
                    while (true) {
                        val event = stream.receive()
                        if (event is ChannelEvent.Closed) return@withTimeout event
                    }
                    @Suppress("UNREACHABLE_CODE")
                    error("unreachable")
                }
            assertEquals(7, closed.reason?.exitCode)
            val failure = assertFailsWith<RpcException> { attach(session, terminal, 80u, 24u) }
            assertEquals(
                "finished",
                failure.data
                    ?.jsonObject
                    ?.get("kind")
                    ?.jsonPrimitive
                    ?.content,
            )
        }

    @Test
    fun plainAttachToFinishedTerminalNeedsFramed() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val framed = HerdrSession.connect(transport, framed = true)
                    try {
                        val terminal = run(framed, "read -r x; exit 7")
                        val stream = attach(framed, terminal, 80u, 24u)
                        stream.write("\r".encodeToByteArray())
                        withTimeout(8_000) {
                            var event = stream.receive()
                            while (event !is ChannelEvent.Closed) event = stream.receive()
                            assertEquals(7, event.reason?.exitCode)
                        }
                        val plainTransport = LocalProcessTransport.start(core.transportConfig())
                        val plain = HerdrSession.connect(plainTransport, framed = false)
                        try {
                            val failure = assertFailsWith<RpcException> { attach(plain, terminal, 80u, 24u) }
                            assertEquals(
                                "needs_framed",
                                failure.data
                                    ?.jsonObject
                                    ?.get("kind")
                                    ?.jsonPrimitive
                                    ?.content,
                            )
                        } finally {
                            plain.close()
                        }
                    } finally {
                        framed.close()
                    }
                }
            }
        }
    }

    private fun assertMode(
        paint: String,
        expected: Char,
    ) {
        val mode =
            Regex("""\u001b\[\?9001([hl])""")
                .findAll(paint)
                .lastOrNull()
                ?.groupValues
                ?.get(1)
        assertEquals(expected.toString(), mode, "last mode in attach stream")
    }

    private fun makeFifo(path: Path): Path {
        val process = ProcessBuilder("mkfifo", path.toString()).start()
        assertTrue(process.waitFor(8, TimeUnit.SECONDS), "mkfifo timed out")
        assertEquals(0, process.exitValue())
        return path
    }

    private fun releaseFifo(path: Path) {
        val process = ProcessBuilder("sh", "-c", """printf 'go\n' > "${'$'}1"""", "sh", path.toString()).start()
        try {
            assertTrue(process.waitFor(8, TimeUnit.SECONDS), "FIFO reader did not become ready")
            assertEquals(0, process.exitValue())
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun queryProbe(): String =
        """
        printf '\033[c\033]11;?\033\\'; r=''
        for i in 1 2 3 4 5; do r="${'$'}r${'$'}(dd bs=256 count=1 2>/dev/null)"; done
        printf '|reply:%s|END|' "${'$'}(printf '%s' "${'$'}r" | od -An -tx1 | tr -d ' \n')"
        read -r x
        """.trimIndent()

    private fun hex(text: String): String =
        text.encodeToByteArray().joinToString("") { byte ->
            (byte.toInt() and 255).toString(16).padStart(2, '0')
        }

    private suspend fun awaitFile(
        path: Path,
        expected: String,
    ) {
        withTimeout(8_000) {
            while (!Files.exists(path) || Files.readString(path) != expected) delay(20)
        }
    }

    private suspend fun awaitText(
        session: HerdrSession,
        terminal: String,
        text: String,
    ) {
        withTimeout(8_000) {
            while (!TerminalReadRpc.read(session, terminal).text.contains(text)) delay(20)
        }
    }

    private suspend fun run(
        session: HerdrSession,
        script: String,
    ): String = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", script))).address

    private suspend fun attach(
        session: HerdrSession,
        terminal: String,
        cols: UShort,
        rows: UShort,
        observe: Boolean = false,
        display: Display? = null,
        resizeNotifications: Boolean = false,
    ): ChannelStream {
        val result =
            TerminalAttachRpc.attach(
                session,
                cols = cols,
                rows = rows,
                terminal = terminal,
                observe = Optional.Value(observe),
                display = if (display == null) Optional.Omitted else Optional.Value(display),
                resizeNotifications = if (resizeNotifications) Optional.Value(true) else Optional.Omitted,
            )
        if (resizeNotifications) assertTrue(result.resizeNotifications)
        return assertNotNull(session.stream(result.channel))
    }

    private suspend fun bytesUntil(
        stream: ChannelStream,
        marker: String,
    ): Int =
        withTimeout(15_000) {
            val text = StringBuilder()
            var bytes = 0
            while (!text.contains(marker)) {
                when (val event = stream.receive()) {
                    is ChannelEvent.Data -> {
                        bytes += event.bytes.size
                        text.append(event.bytes.decodeToString())
                    }

                    is ChannelEvent.Resize -> {
                        Unit
                    }

                    is ChannelEvent.Closed -> {
                        error("stream closed before $marker")
                    }
                }
            }
            bytes
        }

    private suspend fun assertResizeThenData(
        stream: ChannelStream,
        cols: UShort,
        rows: UShort,
    ) {
        withTimeout(8_000) {
            var event = stream.receive()
            while (event is ChannelEvent.Data) event = stream.receive()
            check(event is ChannelEvent.Resize) { "stream closed before resize" }
            assertEquals(cols to rows, event.cols to event.rows)
            val paint = stream.receive()
            check(paint is ChannelEvent.Data) { "expected DATA immediately after resize, got $paint" }
            assertContains(
                paint.bytes.decodeToString(),
                "\u001b[!p",
                message = "resize must be followed by repaint bytes",
            )
        }
    }

    private suspend fun size(
        session: HerdrSession,
        terminal: String,
    ): Pair<UShort, UShort> {
        val record = TerminalGetRpc.get(session, terminal)
        return record.cols to record.rows
    }

    private suspend fun awaitSize(
        session: HerdrSession,
        terminal: String,
        cols: UShort,
        rows: UShort,
    ) {
        withTimeout(8_000) {
            while (size(session, terminal) != cols to rows) delay(20)
        }
    }

    private fun withCore(test: suspend (HerdrSession) -> Unit) {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val session = HerdrSession.connect(transport, framed = true)
                    try {
                        test(session)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }
}
