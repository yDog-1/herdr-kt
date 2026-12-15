package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.IdleOrWorking
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.rpc.generated.WaitResult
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
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PinnedCoreTerminalSendOutcomesTest {
    @Test
    fun waitedSendStartsAndCompletesReportedTurn() =
        withSendCore { session ->
            val address = session.startEcho(afterEcho = "done")
            val text = "two  words \\ path"
            val sent =
                TerminalSendRpc.send(
                    session,
                    address,
                    text,
                    `if` = OptionalNullable.Value(IdleOrWorking.Idle),
                    timeout = OptionalNullable.Value(5.0),
                    wait = Optional.Value(true),
                )
            assertEquals(0uL, sent.turn)
            assertEquals(OptionalNullable.Value("idle"), sent.status)
            assertEquals(OptionalNullable.Value(true), sent.started)
            val waited = assertIs<OptionalNullable.Value<WaitResult>>(sent.wait).value
            assertEquals(address, waited.terminal)
            assertTrue(waited.ended)
            assertEquals("status", waited.reason)
            assertEquals(OptionalNullable.Value("done"), waited.status)
            assertEquals(1uL, waited.turn)
            session.assertReceived(address, text)
        }

    @Test
    fun waitedSendTimesOutWhileReportedTurnIsWorking() =
        withSendCore { session ->
            val address = session.startEcho(afterEcho = "working")
            val sent =
                TerminalSendRpc.send(
                    session,
                    address,
                    "keep working",
                    timeout = OptionalNullable.Value(0.2),
                    wait = Optional.Value(true),
                )
            assertEquals(OptionalNullable.Value(true), sent.started)
            val waited = assertIs<OptionalNullable.Value<WaitResult>>(sent.wait).value
            assertEquals(address, waited.terminal)
            assertFalse(waited.ended)
            assertEquals("timeout", waited.reason)
            assertEquals(OptionalNullable.Value("working"), waited.status)
            session.assertReceived(address, "keep working")
        }

    @Test
    fun waitedSendCanDeliverTextWithoutStartingWork() =
        withSendCore { session ->
            val address = session.startEcho()
            val sent =
                TerminalSendRpc.send(
                    session,
                    address,
                    "stay idle",
                    timeout = OptionalNullable.Value(5.0),
                    wait = Optional.Value(true),
                )
            assertEquals(0uL, sent.turn)
            assertEquals(OptionalNullable.Value("idle"), sent.status)
            assertEquals(OptionalNullable.Value(false), sent.started)
            val waited = assertIs<OptionalNullable.Value<WaitResult>>(sent.wait).value
            assertEquals(address, waited.terminal)
            assertFalse(waited.ended)
            assertEquals("not_started", waited.reason)
            assertEquals(OptionalNullable.Value("idle"), waited.status)
            assertEquals(0uL, waited.turn)
            session.assertReceived(address, "stay idle")
        }

    @Test
    fun blockedAndMismatchedSendsDoNotTypeButForceDoes() =
        withSendCore { session ->
            val address = session.startEcho(initial = "blocked")
            assertSendError(-32000, "blocked") { TerminalSendRpc.send(session, address, "refused") }
            assertSendError(-32000, "status_mismatch") {
                TerminalSendRpc.send(
                    session,
                    address,
                    "mismatch",
                    force = Optional.Value(true),
                    `if` = OptionalNullable.Value(IdleOrWorking.Idle),
                )
            }
            val forced = TerminalSendRpc.send(session, address, "forced", force = Optional.Value(true))
            assertEquals(OptionalNullable.Value("blocked"), forced.status)
            assertEquals(OptionalNullable.Value(false), forced.started)
            assertEquals(OptionalNullable.Omitted, forced.wait)
            session.assertReceived(address, "forced")
        }

    @Test
    fun negativeTimeoutIsRejectedBeforeTyping() =
        withSendCore { session ->
            val address = session.startEcho()
            assertSendError(-32602, "invalid_params") {
                TerminalSendRpc.send(
                    session,
                    address,
                    "invalid",
                    timeout = OptionalNullable.Value(-1.0),
                    wait = Optional.Value(true),
                )
            }
            TerminalSendRpc.send(session, address, "accepted")
            session.assertReceived(address, "accepted")
        }
}

private fun withSendCore(test: suspend (HerdrSession) -> Unit) {
    PinnedCoreFixture.start(mapOf("HC_QUIET_MS" to "0", "HC_SETTLE_MS" to "0", "HC_STARTED_MS" to "1500")).use { core ->
        runBlocking {
            withTimeout(20_000) {
                core.withTerminalPeerSession(test)
            }
        }
    }
}

private suspend fun HerdrSession.startEcho(
    initial: String = "idle",
    afterEcho: String = "",
): String {
    val script =
        """
        set -e
        stty -echo
        report() { printf '\033]7501;state=%s\033\\' "${'$'}1"; }
        report "${'$'}1"
        while IFS= read -r line; do
            printf 'received:<%s>\n' "${'$'}line"
            case "${'$'}2" in
                working) report working ;;
                done) report working; report done ;;
            esac
        done
        """.trimIndent()
    val argv = listOf("sh", "-c", script, "send-echo", initial, afterEcho)
    val address = TerminalRunRpc.run(this, argv = Optional.Value(argv)).address
    while ((TerminalGetRpc.get(this, address).status as? OptionalNullable.Value)?.value?.state != initial) delay(25)
    return address
}

private suspend fun HerdrSession.assertReceived(
    address: String,
    text: String,
) {
    val expected = "received:<$text>"
    while (true) {
        val screen = TerminalReadRpc.read(this, address)
        val lines = screen.text.lines().filter { it.startsWith("received:") }
        if (expected in lines) {
            assertEquals(listOf(expected), lines)
            return
        }
        delay(25)
    }
}

private suspend fun assertSendError(
    code: Int,
    kind: String,
    send: suspend () -> Unit,
) {
    val error = assertFailsWith<RpcException> { send() }
    assertEquals(code, error.code, error.message)
    assertEquals(JsonPrimitive(kind), error.data?.jsonObject?.get("kind"), error.message)
}
