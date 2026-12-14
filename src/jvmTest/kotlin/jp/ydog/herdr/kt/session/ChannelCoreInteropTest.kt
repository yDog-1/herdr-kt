package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.requireIsolatedCoreExecutable
import jp.ydog.herdr.kt.rpc.generated.InitialSize
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * CHANNEL-01 against the pinned Core: a framed attach reply opens the channel before its first
 * paint is routed, channel 0 keeps working while the stream is open, and both sides close it.
 */
class ChannelCoreInteropTest {
    @Test
    fun attachesReadsTheFirstPaintAndDetachesOnThePinnedCore(): Unit =
        runBlocking {
            val session = connectToPinnedCore(framed = true)
            var address: String? = null
            try {
                val run =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("sh", "-c", "printf 'channel-paint'; read line")),
                        size = OptionalNullable.Value(InitialSize(cols = 80u.toUShort(), rows = 24u.toUShort())),
                    )
                address = run.address
                val attached =
                    TerminalAttachRpc.attach(
                        session,
                        cols = 80u.toUShort(),
                        rows = 24u.toUShort(),
                        terminal = run.address,
                    )
                assertTrue(attached.channel != 0u, "attach must name a stream channel")
                assertTrue(attached.automaticInput, "pinned Core advertises automatic input for this path")
                assertEquals(run.address, attached.terminal.address)

                // The session registers the channel while routing the reply, so no paint can be lost
                // between the reply and this lookup.
                val stream = assertNotNull(session.stream(attached.channel), "attach must register its channel")
                val paint = readChannelUntil(stream, "channel-paint")
                assertTrue(paint.isNotEmpty(), "the first paint must reach the caller")

                val live = TerminalGetRpc.get(session, terminal = run.address)
                assertEquals(run.address, live.address)

                stream.close()
                val closed = assertIs<ChannelEvent.Closed>(withTimeout(5_000) { stream.receive() })
                assertNull(closed.reason, "Core answers a viewer detach with an empty close")
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
            }
        }

    @Test
    fun endsTheChannelWithCoresCloseReasonOnThePinnedCore(): Unit =
        runBlocking {
            val session = connectToPinnedCore(framed = true)
            var address: String? = null
            try {
                val run =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("sh", "-c", "printf 'bye'; read line")),
                        size = OptionalNullable.Value(InitialSize(cols = 80u.toUShort(), rows = 24u.toUShort())),
                    )
                address = run.address
                val attached =
                    TerminalAttachRpc.attach(
                        session,
                        cols = 80u.toUShort(),
                        rows = 24u.toUShort(),
                        terminal = run.address,
                    )
                val stream = assertNotNull(session.stream(attached.channel))

                assertTrue(readChannelUntil(stream, "bye").contains("bye"), "program output must reach the caller")
                TerminalKillRpc.kill(session, run.address)
                val end = readChannelToEnd(stream)
                val reason = assertNotNull(end.reason, "Core's close carries a reason")
                assertEquals("killed", reason.reason)
                assertFalse(reason.payload.isEmpty())
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
            }
        }
}

private const val CHANNEL_READ_DEADLINE_MILLIS = 10_000L

private suspend fun connectToPinnedCore(framed: Boolean): HerdrSession {
    val systemEnvironment = System.getenv()
    assumeTrue(
        "Run this test through scripts/build-03/lifecycle.py",
        "HERDR_CORE_EXECUTABLE" in systemEnvironment,
    )
    val environment =
        systemEnvironment.filterKeys { key ->
            key in
                setOf(
                    "HOME",
                    "HC_SESSION",
                    "XDG_RUNTIME_DIR",
                    "XDG_STATE_HOME",
                    "XDG_CONFIG_HOME",
                    "XDG_CACHE_HOME",
                    "XDG_DATA_HOME",
                )
        }
    return HerdrSession.connect(
        LocalProcessTransport.start(
            LocalProcessConfig(
                executable = requireIsolatedCoreExecutable(systemEnvironment),
                arguments = listOf("connect"),
                environment = environment,
            ),
        ),
        framed,
    )
}

private suspend fun readChannelUntil(
    stream: ChannelStream,
    expected: String,
): String {
    val received = StringBuilder()
    withTimeout(CHANNEL_READ_DEADLINE_MILLIS) {
        while (!received.contains(expected)) {
            when (val event = stream.receive()) {
                is ChannelEvent.Data -> received.append(event.bytes.decodeToString())
                is ChannelEvent.Resize -> Unit
                is ChannelEvent.Closed -> error("Core closed the channel before '$expected': ${event.reason?.reason}")
            }
        }
    }
    return received.toString()
}

private class StreamEnd(
    val output: String,
    val reason: ChannelCloseReason?,
)

private suspend fun readChannelToEnd(stream: ChannelStream): StreamEnd {
    val received = StringBuilder()
    var reason: ChannelCloseReason? = null
    var ended = false
    withTimeout(CHANNEL_READ_DEADLINE_MILLIS) {
        while (!ended) {
            when (val event = stream.receive()) {
                is ChannelEvent.Data -> {
                    received.append(event.bytes.decodeToString())
                }

                is ChannelEvent.Resize -> {
                    Unit
                }

                is ChannelEvent.Closed -> {
                    reason = event.reason
                    ended = true
                }
            }
        }
    }
    return StreamEnd(received.toString(), reason)
}
