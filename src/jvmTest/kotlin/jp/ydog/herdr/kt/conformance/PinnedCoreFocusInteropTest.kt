package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.readTextUntil
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class PinnedCoreFocusInteropTest {
    @Test
    fun twoViewersReportFocusLossAndReacquireSizeIndependently(): Unit =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                core.withRecordedSession { a, aWire ->
                    val script =
                        """
                        import sys, tty, os
                        tty.setraw(0)
                        os.write(1, b'\x1b[?1004h|READY|\r\n')
                        for i in range(1, 7):
                            report = sys.stdin.buffer.read(3)
                            os.write(1, f'|{i}:{report.hex()}|\r\n'.encode())
                        sys.stdin.buffer.read(1)
                        """.trimIndent()
                    val address = TerminalRunRpc.run(a, argv = Optional.Value(listOf("python3", "-c", script))).address
                    try {
                        val aGrid = 100u.toUShort() to 30u.toUShort()
                        val bGrid = 120u.toUShort() to 40u.toUShort()
                        val first = attachViewer(a, aWire, address, aGrid)
                        first.report(step = 1, gained = true)

                        core.withRecordedSession { b, bWire ->
                            val second = attachViewer(b, bWire, address, bGrid)
                            second.report(step = 2, gained = true)
                            assertEquals(bGrid, b.grid(address), "B owns size before either viewer reports a loss")

                            second.report(step = 3, gained = false)
                            assertEquals(bGrid, b.grid(address), "B's loss does not hand size control back to A")
                            first.report(step = 4, gained = false)
                            assertEquals(bGrid, a.grid(address), "A's loss does not steal B's size ownership")

                            first.report(step = 5, gained = true)
                            assertEquals(aGrid, a.grid(address), "A's gain restores its own grid")
                            second.report(step = 6, gained = true)
                            assertEquals(bGrid, b.grid(address), "B's gain restores its own grid")
                        }
                    } finally {
                        runCatching { TerminalKillRpc.kill(a, terminal = address) }
                    }
                }
            }
        }

    private suspend fun PinnedCoreFixture.withRecordedSession(test: suspend (HerdrSession, RecordingWrites) -> Unit) {
        val wire = RecordingWrites(connectTransport())
        val session = HerdrSession.connect(wire, framed = true)
        try {
            test(session, wire)
        } finally {
            session.close()
        }
    }

    private suspend fun HerdrSession.grid(address: String): Pair<UShort, UShort> =
        TerminalGetRpc.get(this, terminal = address).let { it.cols to it.rows }

    private suspend fun attachViewer(
        session: HerdrSession,
        wire: RecordingWrites,
        address: String,
        grid: Pair<UShort, UShort>,
    ): FocusViewer {
        val attached = TerminalAttachRpc.attach(session, grid.first, grid.second, address)
        val stream = assertNotNull(session.stream(attached.channel))
        stream.readTextUntil("|READY|")
        assertEquals(grid, session.grid(address), "an active attach applies its grid")
        return FocusViewer(stream, wire)
    }

    private class FocusViewer(
        private val stream: ChannelStream,
        private val wire: RecordingWrites,
    ) {
        suspend fun report(
            step: Int,
            gained: Boolean,
        ) {
            val start = wire.byteCount
            stream.focus(gained)
            // S05: channel u32 LE, FOCUS kind 4, payload length u32 LE = 1, then the focus byte.
            val channelHex = ByteArray(4) { (stream.channel shr (it * 8)).toByte() }.toHexString()
            val payload = if (gained) "01" else "00"
            assertEquals(channelHex + "0401000000" + payload, wire.hexFrom(start), "FOCUS frame at step $step")
            // The raw child numbers the CSI I/O reports it reads, so old paint cannot satisfy this step.
            val report = if (gained) "1b5b49" else "1b5b4f"
            stream.readTextUntil("|$step:$report|")
        }
    }
}
