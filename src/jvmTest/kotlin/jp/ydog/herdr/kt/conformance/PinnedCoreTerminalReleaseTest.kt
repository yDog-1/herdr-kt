package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalInterruptRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeepRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeysRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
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

class PinnedCoreTerminalReleaseTest {
    @Test
    fun keepKillAndRemoveExposeLifecycle() =
        withSession { session ->
            val address = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "100"))).address
            assertEquals("live", TerminalGetRpc.get(session, terminal = address).state)
            assertEquals("live", failureKind { TerminalRmRpc.rm(session, terminal = address) })
            assertEquals(Optional.Value(true), TerminalKeepRpc.keep(session, keep = true, terminal = address).keep)
            assertEquals(Optional.Value(true), TerminalGetRpc.get(session, terminal = address).keep)
            assertEquals(Optional.Value(false), TerminalKeepRpc.keep(session, keep = false, terminal = address).keep)
            assertEquals(Optional.Value(true), TerminalKeepRpc.keep(session, keep = true, terminal = address).keep)
            val killed = TerminalKillRpc.kill(session, terminal = address)
            assertEquals(address, killed.address)
            assertEquals("finished", killed.state)
            assertEquals(OptionalNullable.Value("killed"), killed.reason)
            assertEquals("finished", TerminalGetRpc.get(session, terminal = address).state)
            assertEquals(address, TerminalRmRpc.rm(session, terminal = address).removed)
            assertEquals("not_found", failureKind { TerminalGetRpc.get(session, terminal = address) })
            assertEquals("not_found", failureKind { TerminalKillRpc.kill(session, terminal = address) })
            assertEquals("not_found", failureKind { TerminalKeepRpc.keep(session, keep = true, terminal = address) })
        }

    @Test
    fun sendDeliversTextAndFinishedTerminalRejectsInput() =
        withSession { session ->
            val address =
                TerminalRunRpc
                    .run(
                        session,
                        argv =
                            Optional.Value(
                                listOf("sh", "-c", """read -r line; printf 'received:<%s>\n' "${'$'}line""""),
                            ),
                    ).address
            val sent = TerminalSendRpc.send(session, terminal = address, text = "hello world")
            assertEquals(0uL, sent.turn)
            val waited =
                TerminalWaitRpc.wait(
                    session,
                    terminal = OptionalNullable.Value(address),
                    timeout = OptionalNullable.Value(5.0),
                )
            assertTrue(waited.ended)
            assertEquals(OptionalNullable.Value(0), waited.exitCode)
            assertTrue(TerminalReadRpc.read(session, terminal = address).text.contains("received:<hello world>"))
            assertEquals("finished", failureKind { TerminalSendRpc.send(session, terminal = address, text = "again") })
        }

    @Test
    fun keysAndInterruptReportErrorsAndObservations() =
        withSession { session ->
            val address =
                TerminalRunRpc
                    .run(
                        session,
                        argv = Optional.Value(listOf("sh", "-c", "trap '' INT; echo ready; while :; do sleep 1; done")),
                    ).address
            TerminalWaitRpc
                .wait(
                    session,
                    terminal = OptionalNullable.Value(address),
                    output = OptionalNullable.Value("ready"),
                    timeout = OptionalNullable.Value(5.0),
                )
            assertTrue(TerminalReadRpc.read(session, terminal = address).text.contains("ready"))
            assertEquals(
                "invalid_params",
                failureKind { TerminalKeysRpc.keys(session, terminal = address, keys = listOf("hyper+q")) },
            )
            val interrupted =
                TerminalInterruptRpc.interrupt(session, terminal = address, timeout = OptionalNullable.Value(1.0))
            assertEquals("ctrl+c", interrupted.key)
            assertEquals("unknown", interrupted.outcome)
            assertEquals("live", TerminalGetRpc.get(session, terminal = address).state)
            TerminalKillRpc.kill(session, terminal = address)
            assertEquals("not_found", failureKind { TerminalInterruptRpc.interrupt(session, terminal = "missing") })
        }

    private suspend fun failureKind(block: suspend () -> Unit): String {
        val failure = assertFailsWith<RpcException> { block() }
        return failure.data!!
            .jsonObject
            .getValue("kind")
            .jsonPrimitive.content
    }

    private fun withSession(test: suspend (HerdrSession) -> Unit) {
        PinnedCoreFixture.start(mapOf("HC_SETTLE_MS" to "0", "HC_QUIET_MS" to "0")).use { core ->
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
}
