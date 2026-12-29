package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.EventNotification
import jp.ydog.herdr.kt.events.EventSubscription
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.FinishedEvent
import jp.ydog.herdr.kt.events.LostEvent
import jp.ydog.herdr.kt.events.MissedNotification
import jp.ydog.herdr.kt.events.RemovedEvent
import jp.ydog.herdr.kt.events.RestartedEvent
import jp.ydog.herdr.kt.rpc.generated.InitialSize
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeepRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelCloseReason
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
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
        withCoreSession { session ->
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
            }
        }

    @Test
    fun exposesNormalExitMetadataOnThePinnedCore(): Unit =
        withCoreSession { session ->
            var address: String? = null
            try {
                val run =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("sh", "-c", "read line; exit 7")),
                        size = OptionalNullable.Value(InitialSize(cols = 80u.toUShort(), rows = 24u.toUShort())),
                    )
                address = run.address
                val attached = TerminalAttachRpc.attach(session, 80u, 24u, run.address)
                val stream = assertNotNull(session.stream(attached.channel))
                stream.write("\r".encodeToByteArray())
                val reason = assertNotNull(readChannelToEnd(stream).reason)
                assertEquals("exited", reason.reason)
                assertEquals(7, reason.exitCode)
                assertNull(reason.signal)
                assertTrue(assertNotNull(reason.finishedMs) > 0uL)
                assertEquals(JsonPrimitive("exited"), reason.payload["reason"])
                assertEquals(JsonPrimitive(7), reason.payload["exit_code"])
                assertEquals(JsonNull, reason.payload["signal"])
                assertEquals(JsonPrimitive(reason.finishedMs.toLong()), reason.payload["finished_ms"])
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
            }
        }

    @Test
    fun endsTheChannelWithCoresCloseReasonOnThePinnedCore(): Unit =
        withCoreSession { session ->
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
                assertNull(reason.exitCode)
                assertEquals(1, reason.signal)
                assertTrue(assertNotNull(reason.finishedMs) > 0uL)
                assertFalse(reason.payload.isEmpty())
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
            }
        }

    @Test
    fun exposesServerStopCloseOnThePinnedCore() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val viewer = HerdrSession.connect(core.connectTransport(), framed = true)
                try {
                    val run =
                        TerminalRunRpc.run(
                            viewer,
                            argv = Optional.Value(listOf("/bin/sh", "-c", "printf 'stop-marker'; read -r line")),
                            wait = Optional.Value(false),
                        )
                    val attached = TerminalAttachRpc.attach(viewer, 80u, 24u, run.address)
                    val stream = assertNotNull(viewer.stream(attached.channel))
                    readChannelUntil(stream, "stop-marker")

                    // The fixture's CLI sends server.stop on a separate control connection.
                    core.stopServer()

                    val reason = assertNotNull(readChannelToEnd(stream).reason)
                    assertEquals("server_stop", reason.reason)
                    assertNull(reason.exitCode)
                    assertEquals(1, reason.signal) // The fixture restores the program's default SIGHUP.
                    assertTrue(assertNotNull(reason.finishedMs) > 0uL)

                    val next = withTimeout(CHANNEL_READ_DEADLINE_MILLIS) { stream.receive() }
                    assertEquals("server_stop", assertIs<ChannelEvent.Closed>(next).reason?.reason)
                } finally {
                    viewer.close()
                }
            }
        }
    }

    @Test
    fun exposesSignaledCloseOnThePinnedCore(): Unit =
        withCoreSession { session ->
            // Pinned Core treats signal death as a loss only for kept programs (schema/README.md).
            val program = "printf 'signal-ready'; read -r line && kill -TERM \"\$\$\""
            val run =
                TerminalRunRpc.run(
                    session,
                    argv = Optional.Value(listOf("env", "--default-signal=TERM", "/bin/sh", "-c", program)),
                    keep = Optional.Value(true),
                    wait = Optional.Value(false),
                )
            val attached = TerminalAttachRpc.attach(session, 80u, 24u, run.address)
            val stream = assertNotNull(session.stream(attached.channel))
            readChannelUntil(stream, "signal-ready")

            // Release only the disposable shell, which signals itself without a Core RPC.
            stream.write("\r".encodeToByteArray())
            val reason = assertNotNull(readChannelToEnd(stream).reason)
            assertEquals("signaled", reason.reason)
            assertEquals(15, reason.signal)
            assertNull(reason.exitCode)
            assertNull(reason.finishedMs)
            assertEquals(JsonNull, reason.payload["exit_code"])
            assertEquals(JsonNull, reason.payload["finished_ms"])
        }

    @Test
    fun reattachesToFreshShellAfterTypedLostAndRestarted(): Unit =
        withCoreSession(
            extraEnvironment = mapOf("SHELL" to "/bin/sh", "ENV" to ""),
            baseEnvironment = mapOf("PATH" to checkNotNull(System.getenv("PATH"))),
        ) { session ->
            withTimeout(20_000) {
                val program = "printf 'restart-ready'; read -r line && kill -TERM \"\$\$\""
                val run =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("env", "--default-signal=TERM", "/bin/sh", "-c", program)),
                        keep = Optional.Value(true),
                        wait = Optional.Value(false),
                    )
                val subscription = Events.subscribe(session, terminal = run.address)
                val original = subscription.snapshot.terminals.single()
                assertEquals(run.address, original.address)
                val originalPid = assertIs<OptionalNullable.Value<UInt>>(original.pid).value
                val attached = TerminalAttachRpc.attach(session, 80u, 24u, run.address)
                val stream = assertNotNull(session.stream(attached.channel))
                readChannelUntil(stream, "restart-ready")

                // Only the disposable shell signals itself. The subscription is already active;
                // do not assume the old stream's CLOSE arrives before either notification.
                stream.write("\r".encodeToByteArray())
                val lost = assertIs<LostEvent>(subscription.nextLossOrReplacement())
                assertEquals(run.address, lost.terminal)
                assertEquals("signaled", lost.reason)
                assertNull(lost.exitCode)
                assertEquals(15, lost.signal)
                assertNull(lost.finishedMs)

                val restarted = assertIs<RestartedEvent>(subscription.nextLossOrReplacement())
                assertEquals(run.address, restarted.terminal)
                assertTrue(lost.seq < restarted.seq)
                val replacement = restarted.record
                assertEquals(run.address, replacement.address)
                assertEquals("live", replacement.state)
                assertEquals(Optional.Value(true), replacement.keep)
                assertEquals(listOf("/bin/sh"), replacement.argv)
                val newPid = assertIs<OptionalNullable.Value<UInt>>(replacement.pid).value
                assertNotEquals(originalPid, newPid)

                val reattached = TerminalAttachRpc.attach(session, 80u, 24u, run.address)
                assertEquals(run.address, reattached.terminal.address)
                assertEquals(replacement.pid, reattached.terminal.pid)
                val fresh = assertNotNull(session.stream(reattached.channel))
                // The expected marker is absent from the input itself, so echo cannot satisfy this.
                fresh.write("printf 'fresh-shell-%s\\n' reply\r".encodeToByteArray())
                readChannelUntil(fresh, "fresh-shell-reply")
            }
        }

    @Test
    fun keptProgramExitFinishesItsRecordAndClosesItsChannel(): Unit =
        withCoreSession { session ->
            val run =
                TerminalRunRpc.run(
                    session,
                    argv = Optional.Value(listOf("/bin/sh", "-c", "read -r line; exit 3")),
                    keep = Optional.Value(true),
                    wait = Optional.Value(false),
                )
            assertEquals(Optional.Value(true), TerminalGetRpc.get(session, run.address).keep)
            val attached = TerminalAttachRpc.attach(session, 80u, 24u, run.address)
            val stream = assertNotNull(session.stream(attached.channel))
            stream.write("\r".encodeToByteArray())

            val close = assertNotNull(readChannelToEnd(stream).reason)
            assertEquals("exited", close.reason)
            assertEquals(3, close.exitCode)
            val record = TerminalGetRpc.get(session, run.address)
            assertEquals("finished", record.state)
            assertEquals(OptionalNullable.Value("exited"), record.reason)
            assertEquals(OptionalNullable.Value(3), record.exitCode)
            val live = TerminalListRpc.list(session)
            assertTrue(live.terminals.isEmpty())
            assertEquals(1uL, live.hiddenFinished)
            val listed = TerminalListRpc.list(session, all = Optional.Value(true)).terminals.single()
            assertEquals(run.address, listed.address)
            assertEquals("finished", listed.state)
        }

    @Test
    fun keepTogglesLeaveTheChannelUsableUntilExplicitKill(): Unit =
        withCoreSession { session ->
            val program = "read -r line; printf 'worker-%s' \"\$line\"; read -r line"
            val run =
                TerminalRunRpc.run(
                    session,
                    argv = Optional.Value(listOf("/bin/sh", "-c", program)),
                    wait = Optional.Value(false),
                )
            val attached = TerminalAttachRpc.attach(session, 80u, 24u, run.address)
            val stream = assertNotNull(session.stream(attached.channel))
            for (keep in listOf(true, false, true)) {
                val result = TerminalKeepRpc.keep(session, keep, run.address)
                assertEquals(run.address, result.address)
                assertEquals(Optional.Value(keep), result.keep)
            }
            stream.write("alive\r".encodeToByteArray())
            readChannelUntil(stream, "worker-alive")

            val killed = TerminalKillRpc.kill(session, run.address)
            assertEquals(run.address, killed.address)
            assertEquals("finished", killed.state)
            assertEquals(OptionalNullable.Value("killed"), killed.reason)
            val close = assertNotNull(readChannelToEnd(stream).reason)
            assertEquals("killed", close.reason)
            assertEquals(1, close.signal)
        }

    @Test
    fun keptRunWithoutArgvStartsALiveShell(): Unit =
        withCoreSession(mapOf("SHELL" to "/bin/sh", "ENV" to "")) { session ->
            val run = TerminalRunRpc.run(session, keep = Optional.Value(true), wait = Optional.Value(false))
            val record = TerminalGetRpc.get(session, run.address)
            assertEquals("live", record.state)
            assertEquals(listOf("/bin/sh"), record.argv)
            assertEquals(Optional.Value(true), record.keep)
            assertTrue(assertIs<OptionalNullable.Value<UInt>>(record.pid).value > 0u)
            TerminalKillRpc.kill(session, run.address)
        }
}

private fun withCoreSession(
    extraEnvironment: Map<String, String> = emptyMap(),
    baseEnvironment: Map<String, String> = System.getenv(),
    test: suspend (HerdrSession) -> Unit,
) {
    PinnedCoreFixture.start(extraEnvironment, baseEnvironment).use { core ->
        runBlocking {
            val session = HerdrSession.connect(core.connectTransport(), framed = true)
            try {
                test(session)
            } finally {
                session.close()
            }
        }
    }
}

private suspend fun EventSubscription.nextLossOrReplacement(): EventNotification =
    withTimeout(10_000) {
        var event = receive()
        while (!event.isReplacementRelevant()) {
            event = receive()
        }
        event
    }

// Ignore unrelated fact changes, but surface a gap or a final end instead of waiting past it.
private fun EventNotification.isReplacementRelevant(): Boolean =
    when (this) {
        is LostEvent, is RestartedEvent, is FinishedEvent, is RemovedEvent, is MissedNotification -> true
        else -> false
    }

private const val CHANNEL_READ_DEADLINE_MILLIS = 10_000L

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
