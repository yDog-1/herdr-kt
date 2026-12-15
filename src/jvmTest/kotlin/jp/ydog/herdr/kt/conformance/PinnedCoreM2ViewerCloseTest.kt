package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class PinnedCoreM2ViewerCloseTest {
    @Test
    fun finishedAttachIsRefusedInBothModes() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val framed = HerdrSession.connect(core.connectTransport(), framed = true)
                val plain = HerdrSession.connect(core.connectTransport(), framed = false)
                val terminal = TerminalRunRpc.run(framed, argv = Optional.Value(listOf("sh", "-c", "read x; exit 7")))
                try {
                    val attached = TerminalAttachRpc.attach(framed, 80u, 24u, terminal.address)
                    val stream = assertNotNull(framed.stream(attached.channel))
                    stream.write("\r".encodeToByteArray())
                    withTimeout(10_000) {
                        while (stream.receive() !is ChannelEvent.Closed) Unit
                    }
                    val finished =
                        assertFailsWith<RpcException> {
                            TerminalAttachRpc.attach(framed, 80u, 24u, terminal.address)
                        }
                    assertEquals(
                        "finished",
                        finished.data!!
                            .jsonObject
                            .getValue("kind")
                            .jsonPrimitive.content,
                    )
                    val needsFramed =
                        assertFailsWith<RpcException> {
                            TerminalAttachRpc.attach(plain, 80u, 24u, terminal.address)
                        }
                    assertEquals(
                        "needs_framed",
                        needsFramed.data!!
                            .jsonObject
                            .getValue("kind")
                            .jsonPrimitive.content,
                    )
                } finally {
                    runCatching { TerminalKillRpc.kill(framed, terminal.address) }
                    plain.close()
                    framed.close()
                }
            }
        }
    }
}
