package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreStreamReconnectTest {
    @Test
    fun reconnectsToFreshSnapshotAndPaintOfLiveTerminal(): Unit =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                suspend fun connect(): HerdrSession {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    return HerdrSession.connect(transport, framed = true)
                }
                val control = connect()
                var address: String? = null
                try {
                    address =
                        TerminalRunRpc
                            .run(
                                control,
                                argv =
                                    Optional.Value(
                                        listOf("sh", "-c", "echo before; while read line; do echo got-\$line; done"),
                                    ),
                            ).address
                    val first = connect()
                    try {
                        assertTrue(
                            first.hello.getValue("features").jsonArray.any {
                                it.jsonPrimitive.content == "automatic_input"
                            },
                        )
                        val attached = TerminalAttachRpc.attach(first, 80u, 24u, address)
                        assertTrue(attached.automaticInput)
                        awaitPaint(assertNotNull(first.stream(attached.channel)), "before")
                    } finally {
                        first.close()
                    }
                    TerminalSendRpc.send(control, address, "offline")
                    withTimeout(10_000) {
                        while (!TerminalReadRpc.read(control, address).text.contains("got-offline")) delay(25)
                    }
                    val second = connect()
                    try {
                        assertTrue(
                            second.hello.getValue("features").jsonArray.any {
                                it.jsonPrimitive.content == "automatic_input"
                            },
                        )
                        val snapshot = Events.subscribe(second).snapshot
                        assertTrue(snapshot.terminals.any { it.address == address })
                        val attached = TerminalAttachRpc.attach(second, 80u, 24u, address)
                        assertEquals(address, attached.terminal.address)
                        assertTrue(attached.automaticInput)
                        val stream = assertNotNull(second.stream(attached.channel))
                        awaitPaint(stream, "got-offline")
                        stream.write("online\r".encodeToByteArray())
                        awaitPaint(stream, "got-online")
                    } finally {
                        second.close()
                    }
                } finally {
                    address?.let { runCatching { TerminalKillRpc.kill(control, it) } }
                    control.close()
                }
            }
        }

    private suspend fun awaitPaint(
        stream: ChannelStream,
        marker: String,
    ) {
        withTimeout(10_000) {
            val output = StringBuilder()
            while (!output.contains(marker)) {
                when (val event = stream.receive()) {
                    is ChannelEvent.Data -> output.append(event.bytes.decodeToString())
                    is ChannelEvent.Resize -> Unit
                    is ChannelEvent.Closed -> error("closed before $marker: ${event.reason}")
                }
            }
        }
    }
}
