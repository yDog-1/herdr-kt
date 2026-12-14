package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerStopRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.rpc.generated.WaitResult
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PinnedCoreOfficialKeepProofTest {
    @Test
    fun keptRunWaitReportsSignalLoss() =
        withCore {
            withSession { session ->
                val run =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("sh", "-c", "kill -9 \$\$")),
                        keep = Optional.Value(true),
                        wait = Optional.Value(true),
                        timeout = OptionalNullable.Value(5.0),
                    )
                val waited = assertIs<OptionalNullable.Value<WaitResult>>(run.wait).value
                assertTrue(waited.ended)
                assertEquals("exit", waited.reason)
                assertEquals(OptionalNullable.Value(9), waited.signal)
                val again =
                    TerminalWaitRpc.wait(
                        session,
                        terminal = OptionalNullable.Value(run.address),
                        timeout = OptionalNullable.Value(1.0),
                    )
                assertTrue(again.ended)
                assertEquals("exit", again.reason)
            }
        }

    @Test
    fun keptOrdinaryExitRemainsFinishedAfterStop() =
        withCore {
            val address =
                withSession { session ->
                    val run =
                        TerminalRunRpc.run(
                            session,
                            argv = Optional.Value(listOf("sh", "-c", "exit 1")),
                            keep = Optional.Value(true),
                            wait = Optional.Value(true),
                            timeout = OptionalNullable.Value(5.0),
                        )
                    val waited = assertIs<OptionalNullable.Value<WaitResult>>(run.wait).value
                    assertTrue(waited.ended)
                    assertEquals(OptionalNullable.Value(1), waited.exitCode)
                    assertTrue(ServerStopRpc.stop(session).stopped)
                    run.address
                }
            withSession { session ->
                val record = TerminalGetRpc.get(session, address)
                assertEquals("finished", record.state)
                assertEquals(OptionalNullable.Value(1), record.exitCode)
            }
        }

    private fun withCore(block: suspend PinnedCoreFixture.() -> Unit) {
        PinnedCoreFixture.start().use { core ->
            runBlocking { withTimeout(30_000) { core.block() } }
        }
    }

    private suspend fun <T> PinnedCoreFixture.withSession(block: suspend (HerdrSession) -> T): T {
        val session = HerdrSession.connect(LocalProcessTransport.start(transportConfig()))
        return try {
            block(session)
        } finally {
            session.close()
        }
    }
}
