package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.EventSubscription
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.HeartbeatNotification
import jp.ydog.herdr.kt.events.MissedNotification
import jp.ydog.herdr.kt.events.StatusEvent
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.SessionLimits
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreM3SlowSubscriberTest {
    @Test
    fun plainSubscriberRecoversFromCoreMissedAndReceivesHeartbeat(): Unit =
        runBlocking {
            PinnedCoreFixture.start(mapOf("HC_HEARTBEAT_MS" to "100", "HC_FOREGROUND_MS" to "60000")).use { core ->
                val config = core.transportConfig()
                LocalProcessTransport.start(config).withPlainSession { control ->
                    val gate = ReadGate(LocalProcessTransport.start(config))
                    gate.withPlainSession(SessionLimits(maxQueuedNotifications = 8192)) { slow ->
                        val events = Events.subscribe(slow)
                        assertTrue(events.snapshot.terminals.isEmpty())
                        val terminal =
                            withTimeout(20_000) {
                                gate.pause()
                                control.floodAndAwaitDone(core.scratch)
                            }
                        gate.resume()
                        withTimeout(10_000) { events.assertRecovery(terminal) }
                    }
                }
            }
        }

    private suspend fun ByteStreamTransport.withPlainSession(
        limits: SessionLimits = SessionLimits(),
        block: suspend (HerdrSession) -> Unit,
    ) {
        val session = HerdrSession.connect(this, framed = false, limits = limits)
        try {
            block(session)
        } finally {
            session.close()
        }
    }

    private suspend fun HerdrSession.floodAndAwaitDone(scratch: Path): String {
        val terminal =
            TerminalRunRpc
                .run(
                    this,
                    argv = Optional.Value(listOf("/bin/sh", "-c", FLOOD)),
                    cwd = OptionalNullable.Value(scratch.toString()),
                ).address
        while (TerminalGetRpc.get(this, terminal).statusWord() != "done") {
            delay(20)
        }
        return terminal
    }

    private suspend fun EventSubscription.assertRecovery(terminal: String) {
        var firstMissed: ULong? = null
        var done: ULong? = null
        while (done == null) {
            when (val notice = receive()) {
                is MissedNotification -> {
                    if (firstMissed == null) firstMissed = notice.seq
                    assertEquals(notice.snapshot, snapshot, "the SDK applies each Core recovery snapshot")
                    val recovered = assertNotNull(notice.snapshot.terminals.find { it.address == terminal })
                    if (recovered.statusWord() == "done") done = notice.seq
                }

                is StatusEvent -> {
                    if (notice.terminal == terminal && notice.status?.state == "done") done = notice.seq
                }

                else -> {
                    continue
                }
            }
        }
        val missed = assertNotNull(firstMissed, "Core never reported that the plain subscriber fell behind")
        assertTrue(missed > CORE_PLAIN_QUEUE, "Core reported missed before its queue could fill: $missed")

        var heartbeat = receive()
        while (heartbeat !is HeartbeatNotification) heartbeat = receive()
        assertTrue(heartbeat.seq >= done, "heartbeat ${heartbeat.seq} precedes the recovered state $done")
    }

    private fun Terminal.statusWord(): String? = (status as? OptionalNullable.Value)?.value?.state

    private class ReadGate(
        private val transport: ByteStreamTransport,
    ) : ByteStreamTransport by transport {
        private val pauseRequested = CompletableDeferred<Unit>()
        private val paused = CompletableDeferred<Unit>()
        private val resumed = CompletableDeferred<Unit>()

        suspend fun pause() {
            pauseRequested.complete(Unit)
            paused.await()
        }

        fun resume() {
            resumed.complete(Unit)
        }

        override suspend fun read(
            destination: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (pauseRequested.isCompleted) {
                paused.complete(Unit)
                resumed.await()
            }
            return transport.read(destination, offset, length)
        }
    }

    private companion object {
        const val CORE_PLAIN_QUEUE = 1024uL
        const val FLOOD =
            """r(){ printf '\033]7501;%s\033\\' "$1"; }; """ +
                """i=0; while [ ${'$'}i -lt 3000 ]; do r state=working:progress=0; r state=working:progress=1; """ +
                """i=${'$'}((i+1)); done; r state=done; sleep 100"""
    }
}
