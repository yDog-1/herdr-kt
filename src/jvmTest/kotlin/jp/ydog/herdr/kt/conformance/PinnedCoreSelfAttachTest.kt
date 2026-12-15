package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.PinnedCoreAttach
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PinnedCoreSelfAttachTest {
    @Test
    fun selfCallerIsRefusedButExternalViewerCanAttach() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(40_000) {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val session = HerdrSession.connect(transport, framed = true)
                    var address: String? = null
                    try {
                        address = PinnedCoreAttach.run(session, "sleep 100")
                        val failure =
                            assertFailsWith<RpcException> {
                                TerminalAttachRpc.attach(
                                    session,
                                    80u,
                                    24u,
                                    address,
                                    caller = OptionalNullable.Value(address),
                                )
                            }
                        assertEquals(-32000, failure.code)
                        assertEquals(
                            "refused",
                            failure.data
                                ?.jsonObject
                                ?.getValue("kind")
                                ?.jsonPrimitive
                                ?.content,
                        )
                        assertTrue(failure.message.contains("itself"), failure.message)
                        val viewer = TerminalAttachRpc.attach(session, 80u, 24u, address)
                        assertEquals(address, viewer.terminal.address)
                    } finally {
                        address?.let { runCatching { TerminalKillRpc.kill(session, it) } }
                        session.close()
                    }
                }
            }
        }
}
