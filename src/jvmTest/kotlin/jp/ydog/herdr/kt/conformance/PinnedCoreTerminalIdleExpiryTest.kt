package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.FinishedEvent
import jp.ydog.herdr.kt.events.RemovedEvent
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PinnedCoreTerminalIdleExpiryTest {
    @Test
    fun finishedTerminalDisappearsFromTypedListAfterRetention() =
        runBlocking {
            PinnedCoreFixture.start(extraEnvironment = mapOf("HC_RETAIN_MS" to "5000")).use { core ->
                val session = HerdrSession.connect(core.connectTransport(), framed = true)
                try {
                    val events = Events.subscribe(session)
                    val address = TerminalRunRpc.run(session, argv = Optional.Value(listOf("true"))).address
                    withTimeout(10_000) {
                        while (true) {
                            val event = events.receive()
                            if (event is FinishedEvent && event.terminal == address) break
                        }
                    }
                    val before =
                        TerminalListRpc
                            .list(session, all = Optional.Value(true))
                            .terminals
                            .single { it.address == address }
                    assertEquals("finished", before.state)

                    delay(7_000)
                    val after = TerminalListRpc.list(session, all = Optional.Value(true))
                    assertTrue(after.terminals.none { it.address == address })
                    withTimeout(10_000) {
                        while (true) {
                            val event = events.receive()
                            if (event is RemovedEvent && event.terminal == address) break
                        }
                    }
                } finally {
                    session.close()
                }
            }
        }
}
