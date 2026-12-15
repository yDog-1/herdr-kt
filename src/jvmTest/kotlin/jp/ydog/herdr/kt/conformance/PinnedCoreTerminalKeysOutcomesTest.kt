package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.KeysResult
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeepRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeysRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PinnedCoreTerminalKeysOutcomesTest {
    @Test
    fun keysReturnReportedStatusAndDeliverModeAwareBytes() =
        withKeysCore {
            withKeysSession { session ->
                val probe =
                    """
                    import os, tty
                    tty.setraw(0)
                    os.write(1, b"\x1b[?1h\x1b]7501;state=working\x1b\\\x1b]7501;state=idle\x1b\\ready\r\n")
                    received = b"".join(os.read(0, 1) for _ in range(5))
                    os.write(1, b"received:" + received.hex().encode() + b"\r\n")
                    """.trimIndent()
                val address =
                    TerminalRunRpc
                        .run(
                            session,
                            argv = Optional.Value(listOf("python3", "-I", "-c", probe)),
                            name = OptionalNullable.Value("key-probe"),
                        ).address
                while ("ready" !in TerminalReadRpc.read(session, address).text.lines()) delay(25)

                val expected = KeysResult(turn = 1uL, status = OptionalNullable.Value("idle"))
                assertEquals(expected, TerminalKeysRpc.keys(session, emptyList(), "key-probe"))
                val self = HelloRpc.result(session).core
                assertEquals(expected, TerminalKeysRpc.keys(session, listOf("up", "alt+x"), "${self.id}/key-probe"))

                assertEquals(OptionalNullable.Value(0), session.awaitFinishedTerminal(address).exitCode)
                val output = TerminalReadRpc.read(session, address).text
                assertTrue("received:1b4f411b78" in output.lines(), output)
            }
        }

    @Test
    fun keysDistinguishMalformedMissingAndFinishedTargets() =
        withKeysCore {
            withKeysSession { session ->
                val address = TerminalRunRpc.run(session, argv = Optional.Value(listOf("true"))).address
                session.awaitFinishedTerminal(address)
                val self = HelloRpc.result(session).core
                for (target in listOf("", "${self.id}/", "${self.name}/nested/$address")) {
                    session.assertKeysError(target, -32602, "invalid_params")
                }
                session.assertKeysError("${self.id}/missing", -32000, "not_found")
                session.assertKeysError("no-such-machine/$address", -32000, "machine_unknown")
                session.assertKeysError("${self.name}/$address", -32000, "finished")
            }
        }

    @Test
    fun keysReportUnavailableForParkedLocalTerminal() =
        withKeysCore {
            val config = Files.createDirectories(scratch.resolve("config/herdr-core"))
            Files.writeString(config.resolve("config.toml"), "shell = []\n")
            val address =
                withKeysSession { session ->
                    val target = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "60"))).address
                    assertEquals(Optional.Value(true), TerminalKeepRpc.keep(session, true, target).keep)
                    target
                }
            stopServer()
            withKeysSession { session ->
                val parked = TerminalGetRpc.get(session, address)
                assertEquals("live", parked.state)
                assertEquals(OptionalNullable.Null, parked.pid)
                assertEquals(OptionalNullable.Value("server_stop"), parked.reason)
                session.assertKeysError(address, -32000, "unavailable")
            }
        }
}

private fun withKeysCore(test: suspend PinnedCoreFixture.() -> Unit) =
    PinnedCoreFixture.start(mapOf("HC_QUIET_MS" to "0")).use { core ->
        runBlocking { withTimeout(25_000) { core.test() } }
    }

private suspend fun <T> PinnedCoreFixture.withKeysSession(test: suspend (HerdrSession) -> T): T {
    val session = HerdrSession.connect(connectTransport())
    try {
        return test(session)
    } finally {
        session.close()
    }
}

private suspend fun HerdrSession.awaitFinishedTerminal(address: String) =
    withTimeout(5_000) {
        var record = TerminalGetRpc.get(this@awaitFinishedTerminal, address)
        while (record.state != "finished") {
            delay(25)
            record = TerminalGetRpc.get(this@awaitFinishedTerminal, address)
        }
        record
    }

private suspend fun HerdrSession.assertKeysError(
    target: String,
    code: Int,
    kind: String,
) {
    val failure = assertFailsWith<RpcException>(target) { TerminalKeysRpc.keys(this, listOf("x"), target) }
    assertEquals(code, failure.code, failure.message)
    assertEquals(JsonPrimitive(kind), failure.data?.jsonObject?.get("kind"), failure.message)
}
