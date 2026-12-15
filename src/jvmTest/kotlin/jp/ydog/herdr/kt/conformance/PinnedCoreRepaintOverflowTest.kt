package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.PinnedCoreAttach
import jp.ydog.herdr.kt.session.readTextUntil
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val WINDOW = 256 * 1024
private const val PENDING_LIMIT = 4 * 1024 * 1024
private const val BURST = WINDOW / 2
private const val DEADLINE_MILLIS = 30_000L
private const val PAINT_END = "\u001b[?9001l"
private const val GRID = "\r\nLATEST-GRID"
private const val LIVE = "\r\nLIVE-AGAIN"
private const val FLOOD_BYTE = 120.toByte()

class PinnedCoreRepaintOverflowTest {
    @Test
    fun stalledViewerRepaintsOnlyAfterCrossingThePendingLimit(): Unit =
        runBlocking {
            PinnedCoreFixture.start().use { core ->
                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                try {
                    verifyBoundary(session, crossLimit = false)
                    verifyBoundary(session, crossLimit = true)
                } finally {
                    session.close()
                }
            }
        }

    private suspend fun verifyBoundary(
        session: HerdrSession,
        crossLimit: Boolean,
    ) {
        val terminal = PinnedCoreAttach.run(session, program)
        try {
            withTimeout(DEADLINE_MILLIS) {
                val active = attach(session, terminal)
                active.readTextUntil("READY")
                val stalled = attach(session, terminal)
                assertNotEquals(active.channel, stalled.channel)
                assertContains(stalled.readPaint(), "READY")

                // Credit the initial paint, then leave the stalled stream unread until recovery.
                // The active stream must receive each burst intact before the program emits the next.
                var remaining = WINDOW + PENDING_LIMIT - GRID.length
                while (remaining > 0) {
                    val count = minOf(remaining, BURST)
                    active.emit(count.toString(), ByteArray(count) { FLOOD_BYTE })
                    remaining -= count
                }
                active.emit("grid", GRID.encodeToByteArray())
                if (crossLimit) active.emit("cross", "Z".encodeToByteArray())

                assertEquals(WINDOW, stalled.bufferedByteCount, "unread stream must stop at its credit window")
                assertTrue(ServerStatusRpc.status(session).pid > 0u)
                stalled.expectOutput(ByteArray(WINDOW) { FLOOD_BYTE })

                if (crossLimit) {
                    assertContains(stalled.readPaint(), "LATEST-GRIDZ")
                    active.emit("live", LIVE.encodeToByteArray())
                    stalled.expectOutput(LIVE.encodeToByteArray())
                } else {
                    assertTrue(stalled.nextData().all { it == FLOOD_BYTE }, "4 MiB pending must still replay as DATA")
                }
            }
        } finally {
            withTimeout(DEADLINE_MILLIS) { TerminalKillRpc.kill(session, terminal) }
        }
    }

    private suspend fun attach(
        session: HerdrSession,
        terminal: String,
    ): ChannelStream {
        val channel = TerminalAttachRpc.attach(session, terminal = terminal, cols = 80u, rows = 24u).channel
        return assertNotNull(session.stream(channel))
    }

    private suspend fun ChannelStream.emit(
        command: String,
        bytes: ByteArray,
    ) {
        write("$command\n".encodeToByteArray())
        expectOutput(bytes)
    }

    private suspend fun ChannelStream.expectOutput(expected: ByteArray) {
        var offset = 0
        while (offset < expected.size) {
            val bytes = nextData()
            assertTrue(bytes.size <= expected.size - offset, "unexpected extra DATA at byte $offset")
            assertTrue(bytes.indices.all { bytes[it] == expected[offset + it] }, "unexpected DATA at byte $offset")
            offset += bytes.size
        }
    }

    private suspend fun ChannelStream.readPaint(): String {
        val first = nextData().decodeToString()
        assertEquals('\u0018', first.first(), "expected a repaint (CAN), not queued live DATA")
        val paint = StringBuilder(first)
        while (!paint.endsWith(PAINT_END)) {
            assertTrue(paint.length < WINDOW, "repaint did not end within one credit window")
            paint.append(nextData().decodeToString())
        }
        return paint.toString()
    }

    private suspend fun ChannelStream.nextData(): ByteArray = assertIs<ChannelEvent.Data>(receive()).bytes

    private val program =
        """
        stty -echo -opost || exit 1
        printf READY
        while IFS= read -r command; do
            case "${'$'}command" in
                grid) printf '\r\nLATEST-GRID';;
                cross) printf Z;;
                live) printf '\r\nLIVE-AGAIN';;
                *) head -c "${'$'}command" /dev/zero | tr '\000' x;;
            esac
        done
        """.trimIndent()
}
