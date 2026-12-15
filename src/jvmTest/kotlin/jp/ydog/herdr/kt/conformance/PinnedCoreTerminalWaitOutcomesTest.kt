package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PinnedCoreTerminalWaitOutcomesTest {
    @Test
    fun waitReturnsFinishedTerminalExitCode() =
        withWaitSession { session ->
            val address = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", "exit 4"))).address
            withTimeout(10_000) {
                while (TerminalGetRpc.get(session, address).state != "finished") delay(25)
            }

            val result =
                TerminalWaitRpc.wait(
                    session,
                    terminal = OptionalNullable.Value(address),
                    timeout = OptionalNullable.Value(5.0),
                )
            assertEquals(address, result.terminal)
            assertTrue(result.ended)
            assertEquals("exit", result.reason)
            assertEquals(OptionalNullable.Value(4), result.exitCode)
        }

    @Test
    fun waitReturnsStatusWhileIdleTerminalRemainsLive() =
        withWaitSession { session ->
            val command = """printf '\033]7501;state=idle\033\\'; exec sleep 60"""
            val address = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", command))).address
            withTimeout(10_000) {
                while (true) {
                    val terminal = TerminalGetRpc.get(session, address)
                    val status = terminal.status
                    if (terminal.state == "live" &&
                        status is OptionalNullable.Value && status.value.state == "idle"
                    ) {
                        break
                    }
                    delay(25)
                }
            }

            val result = TerminalWaitRpc.wait(session, terminal = OptionalNullable.Value(address))
            assertEquals(address, result.terminal)
            assertTrue(result.ended)
            assertEquals("status", result.reason)
            assertEquals(OptionalNullable.Value("idle"), result.status)
            assertEquals(OptionalNullable.Null, result.exitCode)
            assertEquals("live", TerminalGetRpc.get(session, address).state)
        }

    @Test
    fun waitReturnsTimeoutWithCurrentWorkingStatus() =
        withWaitSession { session ->
            val command = """printf '\033]7501;state=working\033\\'; exec sleep 60"""
            val address = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", command))).address
            withTimeout(10_000) {
                while (true) {
                    val status = TerminalGetRpc.get(session, address).status
                    if (status is OptionalNullable.Value && status.value.state == "working") break
                    delay(25)
                }
            }

            val result =
                TerminalWaitRpc.wait(
                    session,
                    terminal = OptionalNullable.Value(address),
                    timeout = OptionalNullable.Value(0.5),
                )
            assertEquals(address, result.terminal)
            assertFalse(result.ended)
            assertEquals("timeout", result.reason)
            assertEquals(OptionalNullable.Value("working"), result.status)
            assertEquals(OptionalNullable.Null, result.exitCode)
        }

    @Test
    fun waitMatchesOutputSplitByEscapeSequences() =
        withWaitSession { session ->
            val command = """while :; do printf 'REA\033[31mDY!\033[0m\n'; sleep 0.1; done"""
            val address = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", command))).address
            val result =
                TerminalWaitRpc.wait(
                    session,
                    terminal = OptionalNullable.Value(address),
                    output = OptionalNullable.Value("READY!"),
                    timeout = OptionalNullable.Value(3.0),
                )
            assertEquals(address, result.terminal)
            assertTrue(result.ended)
            assertEquals("output", result.reason)
            assertEquals("live", TerminalGetRpc.get(session, address).state)
        }

    @Test
    fun waitRejectsUnknownTerminalWithStructuredError() =
        withWaitSession { session ->
            val failure =
                assertFailsWith<RpcException> {
                    TerminalWaitRpc.wait(
                        session,
                        terminal = OptionalNullable.Value("t99"),
                        timeout = OptionalNullable.Value(1.0),
                    )
                }
            assertEquals(-32000, failure.code)
            assertEquals(JsonPrimitive("not_found"), failure.data?.jsonObject?.get("kind"))
        }

    private fun withWaitSession(test: suspend (HerdrSession) -> Unit) {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(20_000) {
                    val session = HerdrSession.connect(core.connectTransport(), framed = false)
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
