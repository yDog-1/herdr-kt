package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.CreatedEvent
import jp.ydog.herdr.kt.events.EventSubscription
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.FinishedEvent
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.PinnedCoreAttach
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PinnedCoreFramedEventDeliveryTest {
    @Test
    fun deliversTypedLifecycleEventsAroundAStatusCall(): Unit =
        runBlocking {
            PinnedCoreFixture.start().use { core ->
                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                try {
                    val subscription = Events.subscribe(session)
                    assertTrue(subscription.snapshot.terminals.isEmpty())

                    val address = PinnedCoreAttach.run(session, "exec sleep 60")
                    val created = assertIs<CreatedEvent>(subscription.nextLifecycleEvent())
                    assertEquals(address, created.terminal)
                    assertEquals(address, created.record.address)
                    assertEquals("live", created.record.state)
                    assertTrue(subscription.snapshot.seq < created.seq)

                    val status = ServerStatusRpc.status(session)
                    assertEquals(1uL, status.live)
                    assertEquals(0uL, status.finished)

                    TerminalKillRpc.kill(session, terminal = address)
                    val finished = assertIs<FinishedEvent>(subscription.nextLifecycleEvent())
                    assertEquals(address, finished.terminal)
                    assertEquals("killed", finished.reason)
                    assertTrue(created.seq < finished.seq)
                } finally {
                    session.close()
                }
            }
        }

    private suspend fun EventSubscription.nextLifecycleEvent() =
        withTimeout(10_000) {
            var notification = receive()
            while (notification !is CreatedEvent && notification !is FinishedEvent) {
                notification = receive()
            }
            notification
        }
}
