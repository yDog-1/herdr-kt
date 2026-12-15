package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.PinnedCoreAttach
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Before
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val WINDOW = 256 * 1024
private const val FLOOD = 1024 * 1024
private const val DEADLINE = 30_000L

class PinnedCoreCreditAccountingProofTest {
    private lateinit var core: PinnedCoreFixture

    @Before
    fun startCore() {
        core = PinnedCoreFixture.start()
    }

    @After
    fun stopCore() {
        core.close()
    }

    @Test
    fun consumedBytesCreditOnlyTheirChannelAndUnblockCore(): Unit =
        runBlocking {
            val transport = RecordingTransport(LocalProcessTransport.start(core.transportConfig()))
            val session = HerdrSession.connect(transport, framed = true)
            transport.beginFrames()
            val terminals = mutableListOf<String>()
            try {
                suspend fun attach(): UInt {
                    val script = "read line; head -c $FLOOD /dev/zero | tr '\\0' x; printf DONE; read line"
                    val address = PinnedCoreAttach.run(session, script)
                    terminals += address
                    return TerminalAttachRpc.attach(session, cols = 80u, rows = 24u, terminal = address).channel
                }
                val stalledChannel = attach()
                val activeChannel = attach()
                assertNotEquals(stalledChannel, activeChannel)
                val stalled = assertNotNull(session.stream(stalledChannel))
                val active = assertNotNull(session.stream(activeChannel))
                stalled.write("go\n".encodeToByteArray())
                withTimeout(DEADLINE) {
                    while (stalled.bufferedByteCount < WINDOW) yield()
                }
                assertEquals(WINDOW, stalled.bufferedByteCount)
                active.write("go\n".encodeToByteArray())
                var consumed = 0
                val output = StringBuilder()
                withTimeout(DEADLINE) {
                    while (!output.contains("DONE")) {
                        when (val event = active.receive()) {
                            is ChannelEvent.Data -> {
                                consumed += event.bytes.size
                                output.append(event.bytes.decodeToString())
                                val credits = transport.credits()
                                assertTrue(
                                    credits.all { it.first == activeChannel },
                                    "credit must stay on the consumed channel",
                                )
                                assertEquals(
                                    consumed.toLong(),
                                    credits.sumOf { it.second },
                                    "credit must match consumed bytes",
                                )
                            }

                            is ChannelEvent.Resize -> {
                                Unit
                            }

                            is ChannelEvent.Closed -> {
                                error("stream closed before DONE: ${event.reason}")
                            }
                        }
                    }
                }
                assertTrue(consumed > WINDOW, "credit must let Core send beyond its initial window")
                assertEquals(
                    WINDOW,
                    stalled.bufferedByteCount,
                    "reading the other stream must not credit the stalled stream",
                )
            } finally {
                terminals.forEach { runCatching { TerminalKillRpc.kill(session, it) } }
                session.close()
            }
        }
}

private class RecordingTransport(
    private val delegate: ByteStreamTransport,
) : ByteStreamTransport {
    private val written = ByteArrayOutputStream()
    private var recording = false

    fun beginFrames() = synchronized(written) { recording = true }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int = delegate.read(destination, offset, length)

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val count = delegate.write(source, offset, length)
        synchronized(written) { if (recording) written.write(source, offset, count) }
        return count
    }

    override fun close() = delegate.close()

    fun credits(): List<Pair<UInt, Long>> =
        synchronized(written) {
            val buffer = ByteBuffer.wrap(written.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
            val result = mutableListOf<Pair<UInt, Long>>()
            while (buffer.hasRemaining()) {
                check(buffer.remaining() >= 9)
                val channel = buffer.int.toUInt()
                val kind = buffer.get().toInt() and 0xff
                val length = buffer.int
                check(length >= 0 && length <= buffer.remaining())
                if (kind == 1) {
                    assertEquals(4, length, "CREDIT payload must be one u32")
                    result += channel to (buffer.int.toLong() and 0xffffffffL)
                } else {
                    buffer.position(buffer.position() + length)
                }
            }
            result
        }
}
