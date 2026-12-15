package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreTerminalAttachOutcomesTest {
    @Test
    fun ordinaryRefusalsLeaveFramedSessionUsable() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val framed = HerdrSession.connect(core.connectTransport(), framed = true)
                val plain = HerdrSession.connect(core.connectTransport(), framed = false)
                val terminal =
                    TerminalRunRpc.run(framed, argv = Optional.Value(listOf("sh", "-c", "echo READY; sleep 60")))
                try {
                    val plainError =
                        assertFailsWith<RpcException> { TerminalAttachRpc.attach(plain, 80u, 24u, terminal.address) }
                    assertEquals(-32000, plainError.code)
                    assertEquals(
                        "needs_framed",
                        plainError.data!!
                            .jsonObject
                            .getValue("kind")
                            .jsonPrimitive.content,
                    )
                    val missing =
                        assertFailsWith<RpcException> { TerminalAttachRpc.attach(framed, 80u, 24u, "missing") }
                    assertEquals(-32000, missing.code)
                    assertEquals(
                        "not_found",
                        missing.data!!
                            .jsonObject
                            .getValue("kind")
                            .jsonPrimitive.content,
                    )
                    withTimeout(10_000) {
                        while (!TerminalReadRpc.read(framed, terminal.address).text.contains("READY")) delay(25)
                    }
                    val attached = TerminalAttachRpc.attach(framed, 80u, 24u, terminal.address)
                    assertEquals(terminal.address, attached.terminal.address)
                    val stream = assertNotNull(framed.stream(attached.channel))
                    val paint = assertNotNull(withTimeout(10_000) { stream.receive() } as? ChannelEvent.Data)
                    assertTrue(paint.bytes.decodeToString().contains("READY"))
                } finally {
                    runCatching { TerminalKillRpc.kill(framed, terminal.address) }
                    plain.close()
                    framed.close()
                }
            }
        }
    }
}
