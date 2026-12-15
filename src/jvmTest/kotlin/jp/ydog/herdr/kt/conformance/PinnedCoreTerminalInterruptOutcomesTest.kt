package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.InterruptResult
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalInterruptRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeepRpc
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

class PinnedCoreTerminalInterruptOutcomesTest {
    @Test
    fun interruptReportsStoppedWhenTheProgramReturnsToIdle() =
        withInterruptCore {
            withInterruptSession { session ->
                val address = session.startProbe(InterruptProbe.SETTLES)
                assertEquals("working", session.reportedStatus(address))
                val self = HelloRpc.result(session).core.id

                val result = TerminalInterruptRpc.interrupt(session, "$self/interrupt-probe")
                assertEquals(InterruptResult(key = "esc", outcome = "stopped"), result)
                session.awaitProbeText(address, "received:1b")
                assertEquals("idle", session.reportedStatus(address))
                assertEquals("live", TerminalGetRpc.get(session, address).state)
            }
        }

    @Test
    fun interruptReportsStillWorkingWhenItsWatchExpires() =
        withInterruptCore {
            withInterruptSession { session ->
                val address = session.startProbe(InterruptProbe.STAYS_WORKING)
                assertEquals("working", session.reportedStatus(address))

                val result =
                    withTimeout(5_000) {
                        TerminalInterruptRpc.interrupt(session, address, OptionalNullable.Value(0.2))
                    }
                assertEquals(InterruptResult(key = "esc", outcome = "still_working"), result)
                session.awaitProbeText(address, "received:1b")
                assertEquals("working", session.reportedStatus(address))
                assertEquals("live", TerminalGetRpc.get(session, address).state)
            }
        }

    @Test
    fun interruptReportsUnknownForALiveProgramWithoutStatus() =
        withInterruptCore {
            withInterruptSession { session ->
                val address = session.startProbe(InterruptProbe.SILENT)
                assertEquals(OptionalNullable.Null, TerminalGetRpc.get(session, address).status)

                val result =
                    withTimeout(5_000) {
                        TerminalInterruptRpc.interrupt(session, address, OptionalNullable.Value(0.2))
                    }
                assertEquals(InterruptResult(key = "ctrl+c", outcome = "unknown"), result)
                session.awaitProbeText(address, "received:03")
                assertEquals("live", TerminalGetRpc.get(session, address).state)
            }
        }

    @Test
    fun interruptDistinguishesMalformedMissingAndUnknownMachineTargets() =
        withInterruptCore {
            withInterruptSession { session ->
                val self = HelloRpc.result(session).core.id
                session.assertInterruptError("$self/", -32602, "invalid_params")
                session.assertInterruptError("$self/missing", -32000, "not_found")
                session.assertInterruptError("no-such-machine/t1", -32000, "machine_unknown")
            }
        }

    @Test
    fun interruptReportsUnavailableForAParkedTerminal() =
        withInterruptCore {
            val config = Files.createDirectories(scratch.resolve("config/herdr-core"))
            Files.writeString(config.resolve("config.toml"), "shell = []\n")
            val address =
                withInterruptSession { session ->
                    val target = session.startProbe(InterruptProbe.SILENT)
                    assertEquals(Optional.Value(true), TerminalKeepRpc.keep(session, true, target).keep)
                    target
                }
            stopServer()
            withInterruptSession { session ->
                val parked = TerminalGetRpc.get(session, address)
                assertEquals("live", parked.state)
                assertEquals(OptionalNullable.Null, parked.pid)
                assertEquals(OptionalNullable.Value("server_stop"), parked.reason)
                session.assertInterruptError(address, -32000, "unavailable")
            }
        }
}

private enum class InterruptProbe { SETTLES, STAYS_WORKING, SILENT }

private fun withInterruptCore(test: suspend PinnedCoreFixture.() -> Unit) =
    PinnedCoreFixture.start().use { core ->
        runBlocking { withTimeout(20_000) { core.test() } }
    }

private suspend fun <T> PinnedCoreFixture.withInterruptSession(test: suspend (HerdrSession) -> T): T {
    val session = HerdrSession.connect(connectTransport())
    try {
        return test(session)
    } finally {
        session.close()
    }
}

private suspend fun HerdrSession.startProbe(mode: InterruptProbe): String {
    val program =
        """
        import os, signal, sys, tty
        signal.alarm(30)
        tty.setraw(0)
        mode = sys.argv[1]
        if mode != "SILENT":
            os.write(1, b"\x1b]7501;state=working\x1b\\")
        os.write(1, b"interrupt-ready\r\n")
        received = os.read(0, 1)
        os.write(1, b"received:" + received.hex().encode() + b"\r\n")
        if mode == "SETTLES" and received == b"\x1b":
            os.write(1, b"\x1b]7501;state=idle\x1b\\")
        os.read(0, 1)
        """.trimIndent()
    val result =
        TerminalRunRpc.run(
            this,
            argv = Optional.Value(listOf("python3", "-I", "-c", program, mode.name)),
            name = OptionalNullable.Value("interrupt-probe"),
        )
    awaitProbeText(result.address, "interrupt-ready")
    return result.address
}

private suspend fun HerdrSession.awaitProbeText(
    address: String,
    text: String,
) {
    withTimeout(5_000) {
        while (text !in TerminalReadRpc.read(this@awaitProbeText, address).text.lines()) delay(25)
    }
}

private suspend fun HerdrSession.reportedStatus(address: String) =
    (TerminalGetRpc.get(this, address).status as? OptionalNullable.Value)?.value?.state

private suspend fun HerdrSession.assertInterruptError(
    address: String,
    code: Int,
    kind: String,
) {
    val failure = assertFailsWith<RpcException>(address) { TerminalInterruptRpc.interrupt(this, address) }
    assertEquals(code, failure.code, failure.message)
    assertEquals(JsonPrimitive(kind), failure.data?.jsonObject?.get("kind"), failure.message)
}
