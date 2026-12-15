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

class PinnedCoreFramedEventGapTest {
    @Test
    fun framedSubscribersRecoverFilteredSnapshotsAndReceiveHeartbeat(): Unit =
        runBlocking {
            PinnedCoreFixture.start(mapOf("HC_HEARTBEAT_MS" to "100", "HC_FOREGROUND_MS" to "60000")).use { core ->
                val config = core.transportConfig()
                LocalProcessTransport.start(config).withFramedSession { control ->
                    val limits = SessionLimits(maxQueuedNotifications = 8192)
                    val unfiltered = ReadGate(LocalProcessTransport.start(config))
                    unfiltered.withFramedSession(limits) { allSession ->
                        val filtered = ReadGate(LocalProcessTransport.start(config))
                        filtered.withFramedSession(limits) { filteredSession ->
                            val allEvents = Events.subscribe(allSession)
                            val filteredEvents = Events.subscribe(filteredSession, labels = FILTER)
                            assertTrue(allEvents.snapshot.terminals.isEmpty())
                            assertTrue(filteredEvents.snapshot.terminals.isEmpty())
                            val (other, terminal) =
                                withTimeout(180_000) {
                                    unfiltered.pause()
                                    filtered.pause()
                                    val other =
                                        TerminalRunRpc
                                            .run(control, argv = Optional.Value(listOf("sleep", "100")))
                                            .address
                                    other to control.floodAndAwaitDone(core.scratch)
                                }
                            unfiltered.resume()
                            filtered.resume()
                            withTimeout(90_000) {
                                allEvents.assertRecovery(terminal, setOf(terminal, other))
                                filteredEvents.assertRecovery(terminal, setOf(terminal))
                            }
                        }
                    }
                }
            }
        }

    private suspend fun ByteStreamTransport.withFramedSession(
        limits: SessionLimits = SessionLimits(),
        block: suspend (HerdrSession) -> Unit,
    ) {
        val session = HerdrSession.connect(this, framed = true, limits = limits)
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
                    labels = Optional.Value(FILTER),
                ).address
        while (TerminalGetRpc.get(this, terminal).statusWord() != "done") {
            delay(20)
        }
        return terminal
    }

    private suspend fun EventSubscription.assertRecovery(
        terminal: String,
        expectedAddresses: Set<String>,
    ) {
        var firstMissed: ULong? = null
        var done: ULong? = null
        while (done == null) {
            when (val notice = receive()) {
                is MissedNotification -> {
                    if (firstMissed == null) firstMissed = notice.seq
                    assertEquals(notice.snapshot, snapshot, "the SDK applies each Core recovery snapshot")
                    val addresses =
                        notice.snapshot.terminals
                            .map { it.address }
                            .toSet()
                    assertEquals(expectedAddresses, addresses, "missed snapshot scope")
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
        val missed = assertNotNull(firstMissed, "Core never reported that the framed subscriber fell behind")
        assertTrue(missed > 0uL)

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
        val FILTER = mapOf("source" to "status-flood")
        const val FLOOD =
            """r(){ printf '\033]7501;%s\033\\' "$1"; }; """ +
                """i=0; while [ ${'$'}i -lt 80000 ]; do r state=working:progress=0; r state=working:progress=1; """ +
                """i=${'$'}((i+1)); done; r state=done; sleep 100"""
    }
}
