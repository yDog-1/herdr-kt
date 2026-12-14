package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.IdleOrWorking
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeepRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeysRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.rpc.generated.WaitResult
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PinnedCoreTerminalOperationsTest {
    @Test
    fun labelMergesRemovesAndRejectsInvalidChangesAtomically() =
        terminalCore { session ->
            val address = session.shell("read -r line", name = "worker")
            val initial = mapOf("team" to "ops", "scope" to "night")
            assertEquals(initial, TerminalLabelRpc.label(session, initial, "worker").labels)
            val filter = Optional.Value(mapOf("team" to "ops"))
            assertEquals(
                address,
                TerminalListRpc
                    .list(session, labels = filter)
                    .terminals
                    .single()
                    .address,
            )
            terminalError("invalid_params") {
                TerminalLabelRpc.label(session, mapOf("team" to "wrong", "" to "invalid"), address)
            }
            assertEquals(initial, TerminalGetRpc.get(session, address).labels)
            val cleared = TerminalLabelRpc.label(session, mapOf("team" to ""), address)
            assertEquals(mapOf("scope" to "night"), cleared.labels)
            assertTrue(TerminalListRpc.list(session, labels = filter).terminals.isEmpty())
            TerminalKillRpc.kill(session, address)
            val finished = TerminalLabelRpc.label(session, mapOf("archived" to "yes"), address)
            assertEquals("finished", finished.state)
            assertEquals(mapOf("scope" to "night", "archived" to "yes"), TerminalGetRpc.get(session, address).labels)
            terminalError("not_found") { TerminalLabelRpc.label(session, emptyMap(), "missing") }
            terminalError("machine_unknown") { TerminalLabelRpc.label(session, initial, "missing/t1") }
            session.invalidTerminalParams("label", """{"terminal":"$address","labels":{"team":3}}""")
        }

    @Test
    fun keepTogglesTheSameRecordAndRejectsFinished() =
        terminalCore { session ->
            val address = session.shell("read -r line")
            assertEquals(Optional.Value(false), TerminalGetRpc.get(session, address).keep)
            val kept = TerminalKeepRpc.keep(session, true, address)
            assertEquals(address, kept.address)
            assertEquals(Optional.Value(true), kept.keep)
            assertEquals(Optional.Value(true), TerminalGetRpc.get(session, address).keep)
            assertEquals(Optional.Value(false), TerminalKeepRpc.keep(session, false, address).keep)
            assertEquals(Optional.Value(false), TerminalGetRpc.get(session, address).keep)
            session.invalidTerminalParams("keep", """{"terminal":"$address","keep":"true"}""")
            TerminalKillRpc.kill(session, address)
            terminalError("invalid_params") { TerminalKeepRpc.keep(session, true, address) }
            terminalError("not_found") { TerminalKeepRpc.keep(session, true, "missing") }
        }

    @Test
    fun keysDoNotTypePartialInvalidSequences() =
        terminalCore { session ->
            val address = session.readProbe()
            terminalError("invalid_params") { TerminalKeysRpc.keys(session, listOf("x", "hyper+q"), address) }
            assertEquals(0uL, TerminalKeysRpc.keys(session, emptyList(), address).turn)
            val reply = TerminalKeysRpc.keys(session, listOf("a", "b", "enter"), address, OptionalNullable.Null)
            assertEquals(0uL, reply.turn)
            assertEquals(OptionalNullable.Null, reply.status)
            assertEquals(OptionalNullable.Value(0), session.waitFor(address).exitCode)
            session.screenContains(address, "received:<ab>")
            terminalError("finished") { TerminalKeysRpc.keys(session, listOf("a"), address) }
            terminalError("not_found") { TerminalKeysRpc.keys(session, listOf("a"), "missing") }
            terminalError("machine_unknown") { TerminalKeysRpc.keys(session, listOf("a"), "missing/t1") }
            session.invalidTerminalParams("keys", """{"terminal":"$address","keys":[1]}""")
        }

    @Test
    fun sendSubmitsTextAndReturnsTheWaitedExit() =
        terminalCore { session ->
            val address = session.readProbe()
            terminalError("status_mismatch") {
                TerminalSendRpc.send(session, address, "wrong", `if` = OptionalNullable.Value(IdleOrWorking.Working))
            }
            val sent = TerminalSendRpc.send(session, address, "a b", wait = Optional.Value(true), timeout = opt(5.0))
            assertEquals(0uL, sent.turn)
            assertEquals(OptionalNullable.Null, sent.status)
            assertEquals(OptionalNullable.Null, sent.started)
            val wait = assertIs<OptionalNullable.Value<WaitResult>>(sent.wait).value
            assertEquals(address, wait.terminal)
            assertTrue(wait.ended)
            assertEquals("exit", wait.reason)
            assertEquals(OptionalNullable.Value(0), wait.exitCode)
            session.screenContains(address, "received:<a b>")
            terminalError("finished") { TerminalSendRpc.send(session, address, "late") }
            terminalError("not_found") { TerminalSendRpc.send(session, "missing", "late") }
            terminalError("machine_unknown") { TerminalSendRpc.send(session, "missing/t1", "late") }
            terminalError("invalid_params") {
                TerminalSendRpc.send(session, address, "no", `if` = opt(IdleOrWorking.Unknown("done")))
            }
        }

}

private fun <T> opt(value: T): OptionalNullable<T> = OptionalNullable.Value(value)

private fun terminalCore(test: suspend (HerdrSession) -> Unit) {
    PinnedCoreFixture.start(mapOf("HC_QUIET_MS" to "0", "HC_SETTLE_MS" to "0")).use { core ->
        runBlocking {
            withTimeout(40_000) {
                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = false)
                try {
                    test(session)
                } finally {
                    session.close()
                }
            }
        }
    }
}

private suspend fun HerdrSession.shell(
    script: String,
    name: String? = null,
): String =
    TerminalRunRpc
        .run(
            this,
            argv = Optional.Value(listOf("sh", "-c", script)),
            name = name?.let(::opt) ?: OptionalNullable.Omitted,
        ).address

private suspend fun HerdrSession.waitFor(
    address: String,
    timeout: Double = 5.0,
) = TerminalWaitRpc.wait(this, terminal = opt(address), timeout = opt(timeout))

private suspend fun terminalError(
    kind: String,
    test: suspend () -> Unit,
) {
    val failure = assertFailsWith<RpcException>("expected $kind") { test() }
    assertEquals(if (kind == "invalid_params") -32602 else -32000, failure.code, failure.message)
    assertEquals(
        kind,
        failure.data
            ?.jsonObject
            ?.getValue("kind")
            ?.jsonPrimitive
            ?.content,
        failure.message,
    )
}

private suspend fun HerdrSession.invalidTerminalParams(
    operation: String,
    value: String,
) = terminalError("invalid_params") { call("terminal.$operation", Json.parseToJsonElement(value).jsonObject) }

private suspend fun HerdrSession.screenContains(
    address: String,
    marker: String,
) {
    withTimeout(8_000) {
        while (!TerminalReadRpc.read(this@screenContains, address).text.contains(marker)) delay(25)
    }
}

private suspend fun HerdrSession.readProbe(): String {
    val address = shell("""stty -echo; echo ready; read -r l; printf 'received:<%s>\n' "${'$'}l"""")
    screenContains(address, "ready")
    return address
}
