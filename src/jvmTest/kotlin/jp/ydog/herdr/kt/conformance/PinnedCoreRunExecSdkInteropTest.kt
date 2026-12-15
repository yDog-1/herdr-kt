package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.MachineExecRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.WaitResult
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PinnedCoreRunExecSdkInteropTest {
    @Test
    fun waitedRunReturnsOutputAndExitCode() =
        withCoreSession(
            mapOf("HC_SETTLE_MS" to "0", "HC_QUIET_MS" to "0", "HC_FOREGROUND_MS" to "60000"),
        ) { session ->
            val parent = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", "cat")))
            val child =
                TerminalRunRpc.run(
                    session,
                    argv = Optional.Value(listOf("sh", "-c", "echo hi; exit 3")),
                    caller = OptionalNullable.Value(parent.address),
                    wait = Optional.Value(true),
                )

            assertEquals(OptionalNullable.Value("hi"), child.output)
            val wait = assertIs<OptionalNullable.Value<WaitResult>>(child.wait).value
            assertTrue(wait.ended)
            assertEquals(OptionalNullable.Value(3), wait.exitCode)
        }

    @Test
    fun waitedRunTimeoutLeavesProgramLive() =
        withCoreSession(mapOf("HC_SETTLE_MS" to "0", "HC_QUIET_MS" to "0")) { session ->
            withTimeout(10_000) {
                val run =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("sh", "-c", "exec cat")),
                        wait = Optional.Value(true),
                        timeout = OptionalNullable.Value(0.1),
                    )
                val wait = assertIs<OptionalNullable.Value<WaitResult>>(run.wait).value
                assertEquals(run.address, wait.terminal)
                assertEquals(false, wait.ended)
                assertEquals("timeout", wait.reason)
                assertEquals("live", TerminalGetRpc.get(session, run.address).state)
            }
        }

    @Test
    fun execEchoesBinaryStdinAndClosesOmittedStdin() =
        withCoreSession { session ->
            val payload = ByteArray(300_000) { it.toByte() }
            val echoed =
                MachineExecRpc.exec(
                    session,
                    argv = Optional.Value(listOf("cat")),
                    input = OptionalNullable.Value(Base64.getEncoder().encodeToString(payload)),
                )
            assertEquals(OptionalNullable.Value(0), echoed.code)
            assertContentEquals(payload, Base64.getDecoder().decode(echoed.stdout))

            val closed = MachineExecRpc.exec(session, argv = Optional.Value(listOf("wc", "-c")))
            assertEquals(OptionalNullable.Value(0), closed.code)
            assertEquals("0\n", Base64.getDecoder().decode(closed.stdout).decodeToString())
        }

    private fun withCoreSession(
        environment: Map<String, String> = emptyMap(),
        test: suspend (HerdrSession) -> Unit,
    ) {
        PinnedCoreFixture.start(environment).use { core ->
            runBlocking {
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
