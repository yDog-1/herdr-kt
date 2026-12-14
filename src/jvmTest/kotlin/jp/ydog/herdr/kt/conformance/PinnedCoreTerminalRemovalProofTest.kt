package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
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

class PinnedCoreTerminalRemovalProofTest {
    // Core d21484342a1431b018f41e753b328ad049983649, tests/m1.rs::rm_removes_only_finished_terminals.
    // Existing PinnedCoreTerminalReleaseTest.keepKillAndRemoveExposeLifecycle covers the upstream
    // live error, kill, successful rm, and get not_found. This checks failure atomicity and retry.
    @Test
    fun failedRemovalPreservesTheSameLiveTerminalAndRetryReportsMissing() =
        withSession { session, _ ->
            val address = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "100"))).address
            val failure = assertFailsWith<RpcException> { TerminalRmRpc.rm(session, terminal = address) }
            assertEquals(-32000, failure.code)
            assertEquals(
                "live",
                failure.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
            val afterFailure = TerminalGetRpc.get(session, terminal = address)
            assertEquals(address, afterFailure.address)
            assertEquals("live", afterFailure.state)
            assertEquals(address, TerminalKillRpc.kill(session, terminal = address).address)
            assertEquals(address, TerminalRmRpc.rm(session, terminal = address).removed)
            val retry = assertFailsWith<RpcException> { TerminalRmRpc.rm(session, terminal = address) }
            assertEquals(-32000, retry.code)
            assertEquals(
                "not_found",
                retry.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
        }

    // Core d21484342a1431b018f41e753b328ad049983649,
    // tests/m6.rs::rm_children_go_once_a_waiting_parent_has_the_exit_code.
    // Only the unparented --rm case is covered here, not the waiting-parent case.
    @Test
    fun unparentedAutoRemoveDisappearsAfterExit() =
        withSession { session, core ->
            val gate = core.scratch.resolve("release")
            val address =
                TerminalRunRpc
                    .run(
                        session,
                        argv = Optional.Value(listOf("sh", "-c", "while [ ! -e '$gate' ]; do sleep 0.05; done")),
                        rm = Optional.Value(true),
                    ).address
            assertEquals("live", TerminalGetRpc.get(session, terminal = address).state)
            core.touch("release")
            withTimeout(10_000) {
                while (true) {
                    val result = runCatching { TerminalGetRpc.get(session, terminal = address) }
                    val error = result.exceptionOrNull()
                    if (error != null) {
                        val rpc = error as RpcException
                        assertEquals(-32000, rpc.code)
                        assertEquals(
                            "not_found",
                            rpc.data!!
                                .jsonObject
                                .getValue("kind")
                                .jsonPrimitive.content,
                        )
                        break
                    }
                    delay(50)
                }
            }
        }

    private fun withSession(block: suspend (HerdrSession, PinnedCoreFixture) -> Unit) {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                    try {
                        block(session, core)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }
}
