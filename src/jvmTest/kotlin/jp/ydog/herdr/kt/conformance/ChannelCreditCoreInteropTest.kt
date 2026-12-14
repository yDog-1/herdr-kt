package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.PinnedCoreAttach
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Before
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Core's starting credit for a stream, `wire::WINDOW` at the pinned revision. */
private const val STARTING_WINDOW_BYTES = 256 * 1024

/** Output larger than the starting window, so a stream without credit stops part way. */
private const val FLOOD_BYTES = 1024 * 1024

private const val FLOOD_DEADLINE_MILLIS = 20_000L
private const val STALL_DEADLINE_MILLIS = 20_000L
private const val CHANNEL_ZERO_DEADLINE_MILLIS = 2_000L
private const val BUFFER_SAMPLE_MILLIS = 20L
private const val QUIET_MILLIS = 200L

/**
 * CHANNEL-02 against the pinned Core: a caller that keeps reading receives output past Core's
 * starting window, and a caller that stops reading holds no more than that window while channel 0
 * keeps answering.
 */
class ChannelCreditCoreInteropTest {
    private lateinit var core: PinnedCoreFixture

    @Before
    fun startCore() {
        core = PinnedCoreFixture.start()
    }

    @After
    fun stopCore() {
        core.close()
    }

    private fun transport(): LocalProcessTransport = LocalProcessTransport.start(core.transportConfig())

    private suspend fun connect(framed: Boolean = true): HerdrSession = HerdrSession.connect(transport(), framed)

    @Test
    fun keepsDeliveringPastTheStartingWindowOnThePinnedCore(): Unit =
        runBlocking {
            val session = connect()
            var address: String? = null
            try {
                address = PinnedCoreAttach.run(session, floodScript())
                val stream = assertNotNull(session.stream(attachTo(session, address)))
                stream.write("go\n".encodeToByteArray())
                val received = stream.readTextUntil("DONE", FLOOD_DEADLINE_MILLIS)
                assertTrue(
                    received.length >= FLOOD_BYTES,
                    "the caller must receive the whole flood, not stop at $STARTING_WINDOW_BYTES bytes: " +
                        "got ${received.length}",
                )
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
            }
        }

    @Test
    fun boundsAStalledCallerAndKeepsChannelZeroAnsweringOnThePinnedCore(): Unit =
        runBlocking {
            val session = connect()
            var address: String? = null
            try {
                address = PinnedCoreAttach.run(session, floodScript())
                val stream = assertNotNull(session.stream(attachTo(session, address)))
                stream.write("go\n".encodeToByteArray())
                awaitStalledWindow(stream)
                assertEquals(
                    STARTING_WINDOW_BYTES,
                    stream.bufferedByteCount,
                    "a caller that stops reading must hold exactly Core's starting window, no more",
                )
                delay(QUIET_MILLIS)
                assertEquals(
                    STARTING_WINDOW_BYTES,
                    stream.bufferedByteCount,
                    "a stalled caller's buffer must stop growing",
                )

                val status = withTimeout(CHANNEL_ZERO_DEADLINE_MILLIS) { session.call("server.status") }
                val pid =
                    status.jsonObject
                        .getValue("pid")
                        .jsonPrimitive
                        .content
                        .toLong()
                assertTrue(pid > 0, "channel 0 must answer while the stream is stalled")

                val received = stream.readTextUntil("DONE", FLOOD_DEADLINE_MILLIS)
                assertTrue(
                    received.length >= FLOOD_BYTES,
                    "reading again must resume delivery of the whole flood: got ${received.length}",
                )
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
            }
        }
}

/** Waits for one line of input first, so the caller attaches before any of the flood exists. */
private fun floodScript(): String = "read line; head -c $FLOOD_BYTES /dev/zero | tr '\\0' x; printf 'DONE'; read line"

private suspend fun attachTo(
    session: HerdrSession,
    address: String,
): UInt =
    TerminalAttachRpc
        .attach(
            session,
            cols = 80u.toUShort(),
            rows = 24u.toUShort(),
            terminal = address,
        ).channel

/** Waits until Core has spent the whole starting window on a caller that reads nothing. */
private suspend fun awaitStalledWindow(stream: ChannelStream) {
    withTimeout(STALL_DEADLINE_MILLIS) {
        while (stream.bufferedByteCount < STARTING_WINDOW_BYTES) delay(BUFFER_SAMPLE_MILLIS)
    }
}

private suspend fun ChannelStream.readTextUntil(
    needle: String,
    deadlineMillis: Long,
): String =
    withTimeout(deadlineMillis) {
        val text = StringBuilder()
        while (!text.contains(needle)) {
            when (val event = receive()) {
                is ChannelEvent.Data -> text.append(event.bytes.decodeToString())
                is ChannelEvent.Resize -> Unit
                is ChannelEvent.Closed -> error("Core closed the stream before '$needle': ${event.reason?.reason}")
            }
        }
        text.toString()
    }
