package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AutomaticInputCoreInteropTest {
    @Test
    fun confirmedAutomaticInputReachesRawTerminalUnchanged(): Unit =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                var address: String? = null
                try {
                    assertTrue(
                        session.hello.getValue("features").jsonArray.any {
                            it.jsonPrimitive.content == "automatic_input"
                        },
                    )
                    val script =
                        """
                        import os, tty
                        tty.setraw(0)
                        os.write(1, b'|READY|')
                        data = b''
                        while len(data) < 6:
                            data += os.read(0, 6 - len(data))
                        os.write(1, b'|BYTES:' + data.hex().encode() + b'|')
                        os.read(0, 1)
                        """.trimIndent()
                    address =
                        TerminalRunRpc.run(session, argv = Optional.Value(listOf("python3", "-c", script))).address
                    val attached = TerminalAttachRpc.attach(session, 80u, 24u, address)
                    assertTrue(attached.automaticInput)
                    val stream = assertNotNull(session.stream(attached.channel))

                    suspend fun awaitMarker(marker: String) {
                        withTimeout(10_000) {
                            val output = StringBuilder()
                            while (!output.contains(marker)) {
                                when (val event = stream.receive()) {
                                    is ChannelEvent.Data -> output.append(event.bytes.decodeToString())
                                    is ChannelEvent.Resize -> Unit
                                    is ChannelEvent.Closed -> error("terminal closed before $marker: ${event.reason}")
                                }
                            }
                        }
                    }
                    awaitMarker("|READY|")
                    stream.writeAutomaticInput(byteArrayOf(0x1b, 0x5b, 0x30, 0x6e, 0x00, 0xff.toByte()))
                    awaitMarker("|BYTES:1b5b306e00ff|")
                } finally {
                    address?.let { runCatching { TerminalKillRpc.kill(session, it) } }
                    session.close()
                }
            }
        }
}
