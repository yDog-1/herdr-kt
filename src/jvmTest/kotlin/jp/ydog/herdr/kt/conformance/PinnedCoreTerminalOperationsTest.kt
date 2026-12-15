package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Display
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.IdleOrWorking
import jp.ydog.herdr.kt.rpc.generated.InitialSize
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalInterruptRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeepRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeysRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.rpc.generated.WaitResult
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PinnedCoreTerminalOperationsTest {
    @Test
    fun spawnFailureLeavesNoTerminalBehind() =
        terminalCore { session ->
            terminalError("spawn_failed") {
                TerminalRunRpc.run(
                    session,
                    argv = Optional.Value(listOf("/no/such/program")),
                    wait = Optional.Value(false),
                )
            }
            assertTrue(TerminalListRpc.list(session, all = Optional.Value(true)).terminals.isEmpty())
        }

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

    @Test
    fun rmRejectsLiveThenRemovesFinishedRecord() =
        terminalCore { session ->
            val address = session.shell("echo ready; read -r line", name = "worker")
            session.screenContains(address, "ready")
            terminalError("live") { TerminalRmRpc.rm(session, "worker") }
            assertEquals(address, TerminalGetRpc.get(session, "worker").address)
            TerminalKillRpc.kill(session, address)
            assertEquals(address, TerminalRmRpc.rm(session, address, OptionalNullable.Null).removed)
            terminalError("not_found") { TerminalGetRpc.get(session, address) }
            terminalError("not_found") { TerminalRmRpc.rm(session, address) }
        }

    @Test
    fun rmResolvesSelfQualifiedAddressesAndRejectsMalformedTargets() =
        terminalCore { session ->
            val self = HelloRpc.result(session).core
            val address = session.shell("exit 0", name = "worker")
            assertTrue(session.waitFor(address).ended)

            terminalError("invalid_params") { TerminalRmRpc.rm(session, "") }
            terminalError("invalid_params") { TerminalRmRpc.rm(session, "${self.id}/") }
            terminalError("invalid_params") { TerminalRmRpc.rm(session, "${self.name}/nested/$address") }
            terminalError("machine_unknown") { TerminalRmRpc.rm(session, "no-such-machine/$address") }
            assertEquals(address, TerminalGetRpc.get(session, "worker").address)
            assertEquals(address, TerminalRmRpc.rm(session, "${self.name}/worker", opt("unused-caller")).removed)
            terminalError("not_found") { TerminalRmRpc.rm(session, "${self.id}/$address") }
        }

    @Test
    fun rmReportsFailedPersistenceAfterRemovingRecord() =
        terminalCore { session ->
            val address = session.shell("read -r line")
            assertEquals("finished", TerminalKillRpc.kill(session, address).state)
            withBlockedTerminalSave {
                val failure = terminalError("unavailable") { TerminalRmRpc.rm(session, address) }
                assertTrue(failure.message.startsWith("cannot save terminals:"), failure.message)
                assertTrue(failure.message.endsWith("the operation may already have completed"), failure.message)
                terminalError("not_found") { TerminalGetRpc.get(session, address) }
            }
        }

    @Test
    fun interruptReportsEscapeExit() =
        terminalCore { session ->
            val probe =
                """
                import os, tty
                tty.setraw(0)
                os.write(1, b"\x1b]7501;state=working\x1b\\ready\r\n")
                os.write(1, b"received:" + os.read(0, 1).hex().encode())
                raise SystemExit(23)
                """.trimIndent()
            val address = TerminalRunRpc.run(session, argv = Optional.Value(listOf("python3", "-c", probe))).address
            session.screenContains(address, "ready")
            terminalError("invalid_params") { TerminalInterruptRpc.interrupt(session, address, opt(-1.0)) }
            val result = TerminalInterruptRpc.interrupt(session, address, opt(3.0))
            assertEquals("esc", result.key)
            assertEquals("exited", result.outcome)
            assertEquals(OptionalNullable.Value(23), session.waitFor(address).exitCode)
            session.screenContains(address, "received:1b")
            terminalError("finished") { TerminalInterruptRpc.interrupt(session, address) }
        }

    @Test
    fun runAppliesInitialSizeAndDisplayTogether() {
        val written = ByteArrayOutputStream()
        terminalCore(
            wrapTransport = { transport ->
                object : ByteStreamTransport by transport {
                    override suspend fun write(
                        source: ByteArray,
                        offset: Int,
                        length: Int,
                    ): Int {
                        val count = transport.write(source, offset, length)
                        written.write(source, offset, count)
                        return count
                    }
                }
            },
        ) { session ->
            val probe =
                """
                set -e
                stty size
                stty raw -echo min 0 time 10
                printf '\033]11;?\033\\'
                reply=${'$'}(dd bs=256 count=1 2>/dev/null)
                stty sane
                printf '%s' "${'$'}reply" | od -An -c | tr -d ' \n'
                """.trimIndent()
            val run =
                TerminalRunRpc.run(
                    session,
                    argv = Optional.Value(listOf("sh", "-c", probe)),
                    display =
                        opt(
                            Display(
                                fg = opt("#25272c"),
                                bg = opt("#ffffff"),
                                cursor = opt("#25272c"),
                                cell = opt(listOf(9u, 18u)),
                            ),
                        ),
                    size = opt(InitialSize(cols = 80u, rows = 24u)),
                    wait = Optional.Value(true),
                    timeout = opt(5.0),
                )
            val requests =
                written
                    .toByteArray()
                    .decodeToString()
                    .lineSequence()
                    .filter { it.isNotEmpty() }
                    .map { Json.parseToJsonElement(it).jsonObject }
                    .filter { it["method"]?.jsonPrimitive?.content == "terminal.run" }
                    .toList()
            assertEquals(1, requests.size, "outbound terminal.run requests")
            val params = requests.single().getValue("params").jsonObject
            assertEquals(Json.parseToJsonElement("""{"cols":80,"rows":24}"""), params["size"])
            assertEquals(
                Json.parseToJsonElement("""{"fg":"#25272c","bg":"#ffffff","cursor":"#25272c","cell":[9,18]}"""),
                params["display"],
            )
            assertEquals("t1", run.address, "the first terminal in a fresh fixture is t1")

            val output = assertIs<OptionalNullable.Value<String>>(run.output).value
            assertEquals("24 80", output.lineSequence().first().trim())
            assertTrue("11;rgb:ffff/ffff/ffff" in output, "unexpected terminal output: $output")
            val waited = assertIs<OptionalNullable.Value<WaitResult>>(run.wait).value
            assertEquals(OptionalNullable.Value(0), waited.exitCode)
        }
    }

    @Test
    fun readReturnsScreenAndHistory() =
        terminalCore { session ->
            val address =
                TerminalRunRpc
                    .run(
                        session,
                        argv =
                            Optional.Value(
                                listOf("sh", "-c", "seq -f 'line-%02g' 1 19; printf line-20; read -r line"),
                            ),
                        size = opt(InitialSize(cols = 40u, rows = 4u)),
                    ).address
            session.screenContains(address, "line-20")
            val screen = TerminalReadRpc.read(session, address)
            assertEquals("screen", screen.how)
            assertTrue(screen.complete)
            assertEquals((17..20).map { "line-$it" }, screen.text.lines().filter { it.isNotEmpty() })
            val history = TerminalReadRpc.read(session, address, lines = Optional.Value(2u))
            assertEquals("history", history.how)
            assertTrue(history.complete)
            assertEquals((15..20).map { "line-$it" }, history.text.lines().filter { it.isNotEmpty() })
            val longerHistory = TerminalReadRpc.read(session, address, lines = Optional.Value(5u))
            assertEquals("history", longerHistory.how)
            assertTrue(longerHistory.complete)
            assertEquals((12..20).map { "line-$it" }, longerHistory.text.lines().filter { it.isNotEmpty() })
            terminalError("not_found") { TerminalReadRpc.read(session, "missing") }
        }
}

private fun <T> opt(value: T): OptionalNullable<T> = OptionalNullable.Value(value)

private fun terminalCore(
    wrapTransport: (ByteStreamTransport) -> ByteStreamTransport = { it },
    test: suspend PinnedCoreFixture.(HerdrSession) -> Unit,
) {
    PinnedCoreFixture.start(mapOf("HC_QUIET_MS" to "0", "HC_SETTLE_MS" to "0")).use { core ->
        runBlocking {
            withTimeout(40_000) {
                val transport = wrapTransport(LocalProcessTransport.start(core.transportConfig()))
                val session = HerdrSession.connect(transport, framed = false)
                try {
                    core.test(session)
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
): RpcException {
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
    return failure
}

private suspend fun HerdrSession.invalidTerminalParams(
    operation: String,
    value: String,
) {
    terminalError("invalid_params") { call("terminal.$operation", Json.parseToJsonElement(value).jsonObject) }
}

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
