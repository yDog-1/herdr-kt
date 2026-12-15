package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.CreatedEvent
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PinnedCoreOfficialM3EventsCliBoundaryTest {
    @Test
    fun plainSubscriptionReturnsEmptySnapshotThenCreatedEvent(): Unit =
        runBlocking {
            PinnedCoreFixture.start().use { core ->
                withTimeout(10_000) {
                    val control = HerdrSession.connect(core.connectTransport())
                    try {
                        val subscriber = HerdrSession.connect(core.connectTransport())
                        try {
                            val subscription = Events.subscribe(subscriber)
                            assertTrue(subscription.snapshot.terminals.isEmpty())

                            val terminal = TerminalRunRpc.run(control, argv = Optional.Value(listOf("true")))
                            val created = assertIs<CreatedEvent>(subscription.receive())
                            assertEquals(terminal.address, created.terminal)
                        } finally {
                            subscriber.close()
                        }
                    } finally {
                        control.close()
                    }
                }
            }
        }
}
