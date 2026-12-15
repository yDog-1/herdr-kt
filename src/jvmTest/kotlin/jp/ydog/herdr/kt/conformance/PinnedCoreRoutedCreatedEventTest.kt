package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.CreatedEvent
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PinnedCoreRoutedCreatedEventTest {
    @Test
    fun subscriptionReceivesPeerCreatedRecord() =
        withTerminalPeers {
            assertTrue(ServerStatusRpc.status(local).pid > 0u)
            assertTrue(ServerStatusRpc.status(remote).pid > 0u)
            core.withTerminalPeerSession { subscriber ->
                val subscription = Events.subscribe(subscriber)
                assertTrue(subscription.snapshot.terminals.isEmpty())
                val terminal =
                    TerminalRunRpc.run(
                        local,
                        argv = Optional.Value(listOf("sleep", "100")),
                        on = OptionalNullable.Value(TERMINAL_PEER),
                    )
                assertTrue(terminal.address.startsWith("$TERMINAL_PEER/"))
                val created =
                    withTimeout(10_000) {
                        var found: CreatedEvent? = null
                        while (found == null) {
                            val event = subscription.receive()
                            if (event is CreatedEvent && event.terminal == terminal.address) found = event
                        }
                        found
                    }
                assertEquals(terminal.address, created.terminal)
                assertEquals(terminal.address, created.record.address)
            }
        }
}
