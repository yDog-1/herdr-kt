package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.PinnedCoreAttach
import jp.ydog.herdr.kt.session.readTextUntil
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val WINDOW = 256 * 1024
private const val DEADLINE_MILLIS = 30_000L
private const val PAINT_END = "\u001b[?9001l"
private const val QUEUED = "|QUEUED|"
private const val LATEST = "|LATEST|"
private const val LIVE = "|LIVE|"
private val initialGrid = 80u.toUShort() to 24u.toUShort()
private val intermediateGrid = 92u.toUShort() to 30u.toUShort()
private val latestGrid = 108u.toUShort() to 38u.toUShort()

class PinnedCoreObserverResizeBacklogTest {
    @Test
    fun stalledObserverReceivesOnlyLatestGridAndRepaintInsteadOfBacklog(): Unit =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val owner = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                try {
                    val terminal = PinnedCoreAttach.run(owner, program)
                    try {
                        withTimeout(DEADLINE_MILLIS) { verify(core, owner, terminal) }
                    } finally {
                        withTimeout(DEADLINE_MILLIS) { TerminalKillRpc.kill(owner, terminal) }
                    }
                } finally {
                    owner.close()
                }
            }
        }

    private suspend fun verify(
        core: PinnedCoreFixture,
        owner: HerdrSession,
        terminal: String,
    ) {
        val active =
            TerminalAttachRpc.attach(
                owner,
                initialGrid.first,
                initialGrid.second,
                terminal,
                resizeNotifications = Optional.Value(true),
            )
        assertFalse(active.resizeNotifications)
        val leader = assertNotNull(owner.stream(active.channel))
        leader.readTextUntil("|READY|")

        val wire = ObserverResizeWire(LocalProcessTransport.start(core.transportConfig()))
        val viewer = HerdrSession.connect(wire, framed = true)
        try {
            val features =
                viewer.hello
                    .getValue("features")
                    .jsonArray
                    .map { it.jsonPrimitive.content }
            assertContains(features, "resize_notifications")
            wire.recording = true
            val result =
                TerminalAttachRpc.attach(
                    viewer,
                    initialGrid.first,
                    initialGrid.second,
                    terminal,
                    observe = Optional.Value(true),
                    resizeNotifications = Optional.Value(true),
                )
            assertTrue(result.resizeNotifications)
            val observer = assertNotNull(viewer.stream(result.channel))
            observer.expectGrid(initialGrid)
            assertContains(observer.readPaint(), "|READY|")
            assertGrid(viewer, terminal, initialGrid)

            // Without a resize, credit must replay the queued marker after the charged bytes.
            stall(leader, observer)
            observer.expectData(ByteArray(WINDOW) { 'x'.code.toByte() })
            observer.expectData(QUEUED.encodeToByteArray())
            assertGrid(viewer, terminal, initialGrid)

            stall(leader, observer)
            for (grid in listOf(intermediateGrid, latestGrid)) {
                leader.resize(grid.first, grid.second)
                assertGrid(owner, terminal, grid)
            }
            leader.command("paint", "\u001b[2J\u001b[H$LATEST")
            assertEquals(WINDOW, observer.bufferedByteCount)
            assertEquals(listOf(initialGrid), wire.grids(observer.channel))

            observer.expectData(ByteArray(WINDOW) { 'x'.code.toByte() })
            observer.expectGrid(latestGrid)
            val paint = observer.readPaint()
            assertContains(paint, LATEST)
            assertFalse(QUEUED in paint)
            leader.command("live", LIVE)
            observer.expectData(LIVE.encodeToByteArray())
            assertEquals(listOf(initialGrid, latestGrid), wire.grids(observer.channel), "wire RESIZE grids")
        } finally {
            viewer.close()
        }
    }

    private suspend fun stall(
        leader: ChannelStream,
        observer: ChannelStream,
    ) {
        repeat(2) { leader.command("fill", "x".repeat(WINDOW / 2)) }
        leader.command("queue", QUEUED)
        while (observer.bufferedByteCount < WINDOW) delay(10)
        assertEquals(WINDOW, observer.bufferedByteCount, "observer is out of credit before resuming or resizing")
    }

    private suspend fun assertGrid(
        session: HerdrSession,
        terminal: String,
        grid: Pair<UShort, UShort>,
    ) {
        val result = TerminalGetRpc.get(session, terminal = terminal)
        assertEquals(grid, result.cols to result.rows)
    }

    private suspend fun ChannelStream.expectGrid(grid: Pair<UShort, UShort>) {
        val resize = assertIs<ChannelEvent.Resize>(receive())
        assertEquals(grid, resize.cols to resize.rows)
    }

    private suspend fun ChannelStream.command(
        command: String,
        output: String,
    ) {
        write("$command\n".encodeToByteArray())
        expectData(output.encodeToByteArray())
    }

    private suspend fun ChannelStream.expectData(expected: ByteArray) {
        var offset = 0
        while (offset < expected.size) {
            val bytes = assertIs<ChannelEvent.Data>(receive()).bytes
            assertTrue(bytes.size <= expected.size - offset, "extra DATA at byte $offset")
            assertTrue(bytes.indices.all { bytes[it] == expected[offset + it] }, "unexpected DATA at byte $offset")
            offset += bytes.size
        }
    }

    private suspend fun ChannelStream.readPaint(): String {
        val first = assertIs<ChannelEvent.Data>(receive()).bytes.decodeToString()
        assertEquals('\u0018', first.first(), "expected CAN-prefixed repaint, not queued DATA")
        val paint = StringBuilder(first)
        while (!paint.endsWith(PAINT_END)) {
            assertTrue(paint.length < WINDOW, "paint did not end within a window")
            paint.append(assertIs<ChannelEvent.Data>(receive()).bytes.decodeToString())
        }
        return paint.toString()
    }

    private val program =
        """
        stty -echo -opost || exit 1
        printf '|READY|'
        while IFS= read -r command; do
            case "${'$'}command" in
                fill) head -c ${WINDOW / 2} /dev/zero | tr '\000' x;;
                queue) printf '$QUEUED';;
                paint) printf '\033[2J\033[H$LATEST';;
                live) printf '$LIVE';;
            esac
        done
        """.trimIndent()
}

// Typed receive can merge adjacent Resize events. Record the observer's incoming frames before SDK decoding.
private class ObserverResizeWire(
    private val delegate: ByteStreamTransport,
) : ByteStreamTransport by delegate {
    private val input = ByteArrayOutputStream()

    @Volatile
    var recording = false

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int =
        delegate.read(destination, offset, length).also { count ->
            if (recording && count > 0) input.write(destination, offset, count)
        }

    fun grids(channel: UInt): List<Pair<UShort, UShort>> =
        buildList {
            val bytes = ByteBuffer.wrap(input.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
            while (bytes.remaining() >= 9) {
                val frameChannel = bytes.int.toUInt()
                val kind = bytes.get().toInt()
                val length = bytes.int
                if (length > bytes.remaining()) break
                val end = bytes.position() + length
                if (frameChannel == channel && kind == 3) {
                    assertEquals(4, length, "RESIZE payload is two u16 values")
                    add(bytes.short.toUShort() to bytes.short.toUShort())
                }
                bytes.position(end)
            }
        }
}
