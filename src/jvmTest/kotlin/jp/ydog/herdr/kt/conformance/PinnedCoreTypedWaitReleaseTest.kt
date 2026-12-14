package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PinnedCoreTypedWaitReleaseTest {
    @Test
    fun workStopsWithExactWord() =
        scenario {
            val t = agent("r state=working; w a; r state=done:msg=b2s=; sleep 100")
            state(t, "working")
            val pending = async { wait(t) }
            active(pending)
            core.touch("a")
            val result = pending.await()
            assertTrue(result.ended)
            assertEquals("status", result.reason)
            assertEquals(OptionalNullable.Value("done"), result.status)
            assertEquals(1uL, result.turn)
        }

    @Test
    fun stoppedReturnsImmediatelyAndWorkingTimesOut() =
        scenario {
            val t = agent("r state=done; w go; r state=working; sleep 100")
            state(t, "done")
            val stopped = withTimeout(2_000) { wait(t, timeout = 5.0) }
            assertTrue(stopped.ended)
            assertEquals("status", stopped.reason)
            assertEquals(OptionalNullable.Value("done"), stopped.status)
            core.touch("go")
            state(t, "working")
            val check = wait(t, timeout = 0.5)
            assertFalse(check.ended)
            assertEquals("timeout", check.reason)
            assertEquals(OptionalNullable.Value("working"), check.status)
        }

    @Test
    fun errorEndsOutputWait() =
        scenario {
            val t = agent("r state=working; w a; r state=error; sleep 100")
            state(t, "working")
            val pending = async { wait(t, output = "never printed") }
            active(pending)
            core.touch("a")
            val result = pending.await()
            assertTrue(result.ended)
            assertEquals("status", result.reason)
            assertEquals(OptionalNullable.Value("error"), result.status)
        }

    @Test
    fun quickFlickerIsNotMissed() =
        scenario {
            val t =
                agent(
                    "r state=working; w a; r state=blocked:kind=permission; " +
                        "r state=working; echo AFTER-FLICKER; sleep 100",
                )
            state(t, "working")
            val pending = async { wait(t) }
            active(pending)
            core.touch("a")
            val result = pending.await()
            await { TerminalReadRpc.read(session, terminal = t).text.contains("AFTER-FLICKER") }
            state(t, "working")
            assertEquals(OptionalNullable.Value("blocked"), result.status)
        }

    @Test
    fun silentProgramWaitsUntilExit() =
        scenario {
            val t = agent("w a; exit 4")
            val pending = async { wait(t) }
            active(pending, 800)
            core.touch("a")
            val result = pending.await()
            assertEquals("exit", result.reason)
            assertEquals(OptionalNullable.Value(4), result.exitCode)
        }

    @Test
    fun workingProgramWaitsUntilExit() =
        scenario {
            val t = agent("r state=working; w a; exit 4")
            state(t, "working")
            val pending = async { wait(t) }
            active(pending)
            core.touch("a")
            val result = pending.await()
            assertEquals("exit", result.reason)
            assertEquals(OptionalNullable.Value(4), result.exitCode)
        }

    @Test
    fun freshOutputAndExitEndOutputWaits() =
        scenario {
            val t = agent("r state=working; echo READY-early; w a; r state=idle; w b; echo READY-now; w c; exit 4")
            await { TerminalReadRpc.read(session, terminal = t).text.contains("READY-early") }
            val pending = async { wait(t, output = "READY") }
            active(pending)
            core.touch("a")
            state(t, "idle")
            active(pending, 200)
            core.touch("b")
            assertEquals("output", pending.await().reason)
            val exiting = async { wait(t, output = "never printed") }
            active(exiting)
            core.touch("c")
            val result = exiting.await()
            assertEquals("exit", result.reason)
            assertEquals(OptionalNullable.Value(4), result.exitCode)
            assertEquals("exit", withTimeout(2_000) { wait(t) }.reason)
        }

    private fun scenario(block: suspend Scenario.() -> Unit) {
        PinnedCoreFixture
            .start(
                mapOf(
                    "HC_SETTLE_MS" to "0",
                    "HC_QUIET_MS" to "0",
                    "HC_STARTED_MS" to "1500",
                    "HC_FOREGROUND_MS" to "60000",
                ),
            ).use { core ->
                runBlocking {
                    withTimeout(30_000) {
                        val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                        try {
                            val waitSession = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                            try {
                                coroutineScope { Scenario(core, session, waitSession, this).block() }
                            } finally {
                                waitSession.close()
                            }
                        } finally {
                            session.close()
                        }
                    }
                }
            }
    }

    private class Scenario(
        val core: PinnedCoreFixture,
        val session: HerdrSession,
        private val waitSession: HerdrSession,
        scope: CoroutineScope,
    ) : CoroutineScope by scope {
        suspend fun agent(body: String): String {
            val script =
                """r(){ printf '\033]7501;%s\033\\' "${'$'}1"; }; """ +
                    """w(){ while [ ! -e ${core.scratch}/${'$'}1 ]; do sleep 0.02; done; }; """ + body
            return TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", script))).address
        }

        suspend fun state(
            terminal: String,
            expected: String,
        ) {
            await {
                (TerminalGetRpc.get(session, terminal = terminal).status as? OptionalNullable.Value)
                    ?.value
                    ?.state == expected
            }
        }

        suspend fun await(predicate: suspend () -> Boolean) {
            withTimeout(5_000) {
                while (!predicate()) delay(20)
            }
        }

        suspend fun wait(
            terminal: String,
            output: String? = null,
            timeout: Double = 10.0,
        ) = TerminalWaitRpc.wait(
            waitSession,
            terminal = OptionalNullable.Value(terminal),
            output = if (output == null) OptionalNullable.Omitted else OptionalNullable.Value(output),
            timeout = OptionalNullable.Value(timeout),
        )

        suspend fun active(
            pending: kotlinx.coroutines.Deferred<*>,
            milliseconds: Long = 300,
        ) {
            delay(milliseconds)
            assertTrue(pending.isActive, "wait must still be pending before the marker")
        }
    }
}
