package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.CreatedEvent
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.FinishedEvent
import jp.ydog.herdr.kt.events.ForegroundEvent
import jp.ydog.herdr.kt.events.HeartbeatNotification
import jp.ydog.herdr.kt.events.LabelsEvent
import jp.ydog.herdr.kt.events.RemovedEvent
import jp.ydog.herdr.kt.events.StatusEvent
import jp.ydog.herdr.kt.events.TerminalEventNotification
import jp.ydog.herdr.kt.events.TurnEvent
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PinnedCoreOfficialM3SnapshotOrderTest {
    @Test
    fun typedEventsFollowTheExistingTerminalSnapshotInOrder(): Unit =
        runBlocking {
            PinnedCoreFixture.start().use { core ->
                withTimeout(45_000) {
                    core.withPlainSession { control ->
                        val before = core.runShell(control, "exec sleep 100")
                        core.withPlainSession { subscriber ->
                            val subscription = Events.subscribe(subscriber)
                            val snapshot = subscription.snapshot
                            assertEquals(listOf(before), snapshot.terminals.map { it.address })
                            assertEquals("live", snapshot.terminals.single().state)

                            val target = core.runShell(control, TARGET_SCRIPT)
                            var seq = snapshot.seq

                            suspend fun nextEvent(): TerminalEventNotification {
                                while (true) {
                                    val notification = subscription.receive()
                                    if (notification is ForegroundEvent || notification is HeartbeatNotification) {
                                        continue
                                    }
                                    val event = assertIs<TerminalEventNotification>(notification)
                                    assertEquals(target, event.terminal)
                                    val current = requireNotNull(event.seq)
                                    assertTrue(current > seq, "Event seq $current must follow $seq: $event")
                                    seq = current
                                    return event
                                }
                            }

                            val created = assertIs<CreatedEvent>(nextEvent())
                            assertEquals(target, created.record.address)
                            assertEquals("live", created.record.state)

                            val labels = mapOf("role" to "x")
                            TerminalLabelRpc.label(control, labels, target)
                            assertEquals(labels, assertIs<LabelsEvent>(nextEvent()).labels)

                            core.touch("working")
                            assertEquals("working", assertIs<StatusEvent>(nextEvent()).status?.state)
                            core.touch("done")
                            assertEquals("done", assertIs<StatusEvent>(nextEvent()).status?.state)
                            val turn = assertIs<TurnEvent>(nextEvent())
                            assertEquals(1uL, turn.turn)
                            assertEquals("done", turn.state)

                            core.touch("exit")
                            assertNull(assertIs<StatusEvent>(nextEvent()).status)
                            val finished = assertIs<FinishedEvent>(nextEvent())
                            assertEquals("exited", finished.reason)
                            assertEquals(0, finished.exitCode)

                            assertEquals(target, TerminalRmRpc.rm(control, target).removed)
                            assertIs<RemovedEvent>(nextEvent())
                        }
                    }
                }
            }
        }

    private companion object {
        const val TARGET_SCRIPT =
            """w(){ while [ ! -f "$1" ]; do sleep 0.02; done; }; r(){ printf '\033]7501;state=%s\033\\' "$1"; }; """ +
                "w working; r working; w done; r done; w exit; exit 0"

        suspend fun <T> PinnedCoreFixture.withPlainSession(block: suspend (HerdrSession) -> T): T {
            val transport = LocalProcessTransport.start(transportConfig())
            return try {
                val session = HerdrSession.connect(transport, framed = false)
                try {
                    block(session)
                } finally {
                    session.close()
                }
            } finally {
                transport.close()
            }
        }

        suspend fun PinnedCoreFixture.runShell(
            session: HerdrSession,
            script: String,
        ): String =
            TerminalRunRpc
                .run(
                    session,
                    argv = Optional.Value(listOf("/bin/sh", "-c", script)),
                    cwd = OptionalNullable.Value(scratch.toString()),
                ).address
    }
}
