package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.EventsSubscribeRpc
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.session.HerdrSession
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

class PinnedCoreSubscribeOutcomesTest {
    @Test
    fun unknownSelectorsReturnErrorsWithoutEndingTheSession() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(10_000) {
                    val session =
                        HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                    try {
                        for (children in listOf(false, true)) {
                            val missing = OptionalNullable.Value("t99")
                            val error =
                                assertFailsWith<RpcException> {
                                    EventsSubscribeRpc.subscribe(
                                        session,
                                        terminal = if (children) OptionalNullable.Omitted else missing,
                                        childrenOf = if (children) missing else OptionalNullable.Omitted,
                                    )
                                }
                            assertEquals(-32000, error.code)
                            assertEquals(
                                "not_found",
                                error.data!!
                                    .jsonObject
                                    .getValue("kind")
                                    .jsonPrimitive
                                    .content,
                            )
                            assertTrue(ServerStatusRpc.status(session).pid > 0u)
                        }
                        val result = EventsSubscribeRpc.subscribe(session)
                        assertTrue(result.terminals.isEmpty())
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }
}
