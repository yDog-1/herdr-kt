package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.IdleOrWorking
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PinnedCoreTypedSendAcceptanceTest {
    @Test
    fun negativeTimeoutIsRejectedBeforeTyping() =
        withSendCore { session ->
            val address = startSendProbe(session, "idle")
            awaitSendStatus(session, address, "idle")
            val error =
                assertFailsWith<RpcException> {
                    TerminalSendRpc.send(
                        session,
                        address,
                        "hello",
                        timeout = OptionalNullable.Value(-1.0),
                        wait = Optional.Value(true),
                    )
                }
            assertEquals(
                "invalid_params",
                error.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
            TerminalSendRpc.send(session, address, "after")
            val output = awaitSendOutput(session, address, "got:after")
            assertFalse(output.contains("got:hello"), output)
        }

    @Test
    fun blockedAndConditionalSendsDoNotTypeButForceDoes() =
        withSendCore { session ->
            val address = startSendProbe(session, "blocked:kind=permission")
            awaitSendStatus(session, address, "blocked")
            val blocked = assertFailsWith<RpcException> { TerminalSendRpc.send(session, address, "refused") }
            assertEquals(
                "blocked",
                blocked.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
            assertTrue(blocked.message.contains("permission"), blocked.message)
            TerminalSendRpc.send(session, address, "forced", force = Optional.Value(true))
            awaitSendOutput(session, address, "got:forced")
            awaitSendStatus(session, address, "idle")
            val mismatch =
                assertFailsWith<RpcException> {
                    TerminalSendRpc.send(
                        session,
                        address,
                        "mismatch",
                        `if` = OptionalNullable.Value(IdleOrWorking.Working),
                    )
                }
            assertEquals(
                "status_mismatch",
                mismatch.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
            TerminalSendRpc.send(session, address, "after")
            val output = awaitSendOutput(session, address, "got:after")
            assertTrue(output.indexOf("got:forced") < output.indexOf("got:after"), output)
            assertFalse(output.contains("got:refused"), output)
            assertFalse(output.contains("got:mismatch"), output)
        }

    private fun withSendCore(test: suspend (HerdrSession) -> Unit) {
        val environment = mapOf("HC_QUIET_MS" to "100", "HC_STARTED_MS" to "200", "HC_FOREGROUND_MS" to "60000")
        PinnedCoreFixture.start(environment).use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                    try {
                        test(session)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    private suspend fun startSendProbe(
        session: HerdrSession,
        state: String,
    ): String =
        TerminalRunRpc
            .run(
                session,
                argv =
                    Optional
                        .Value(
                            listOf(
                                "sh",
                                "-c",
                                """stty -echo; r(){ printf '\033]7501;%s\033\\' "${'$'}1"; }; """ +
                                    """r state=$state; while read -r l; do echo got:${'$'}l; r state=idle; done""",
                            ),
                        ),
            ).address

    private suspend fun awaitSendStatus(
        session: HerdrSession,
        address: String,
        state: String,
    ) {
        withTimeout(5_000) {
            while ((TerminalGetRpc.get(session, address).status as? OptionalNullable.Value)?.value?.state != state) {
                delay(25)
            }
        }
    }

    private suspend fun awaitSendOutput(
        session: HerdrSession,
        address: String,
        marker: String,
    ): String =
        withTimeout(5_000) {
            while (true) {
                val text = TerminalReadRpc.read(session, address).text
                if (text.contains(marker)) return@withTimeout text
                delay(25)
            }
            error("unreachable")
        }
}
