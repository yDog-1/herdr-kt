package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.InitialSize
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ReadResult
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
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

class PinnedCoreTerminalReadOutcomesTest {
    @Test
    fun finishedReadDistinguishesRetainedAndMissingOutputAfterRestart() =
        withReadCore { core, session ->
            val retained = session.finishWithOutput("retained")
            val missing = session.finishWithOutput("missing")
            val expected = ReadResult(numberedLines(5), true, "history")
            assertEquals(expected, TerminalReadRpc.read(session, retained, lines = Optional.Value(2u)))
            assertEquals(ReadResult(numberedLines(7), true, "screen"), TerminalReadRpc.read(session, missing))

            core.stopServer()
            val snapshots = core.documentStore.resolveSibling("screens")
            Files.move(snapshots.resolve("$missing.snap"), core.scratch.resolve("missing.snap"))
            core.startReplacement()
            core.withTerminalPeerSession { after ->
                assertEquals("finished", TerminalGetRpc.get(after, retained).state)
                assertEquals(expected, TerminalReadRpc.read(after, retained, lines = Optional.Value(2u)))
                assertEquals("finished", TerminalGetRpc.get(after, missing).state)
                assertEquals(ReadResult("", false, "screen"), TerminalReadRpc.read(after, missing))
                assertEquals(
                    ReadResult("", false, "history"),
                    TerminalReadRpc.read(after, missing, lines = Optional.Value(2u)),
                )
            }
        }

    @Test
    fun liveFullScreenReadStitchesTextButFinishedHistoryIsIncomplete() =
        withReadCore { core, session ->
            val script = core.copyReadResource("terminal-read-tui.py")
            val address = session.startFullScreen(script, "idle")
            val screen = session.awaitRead(address, "ready:idle")
            assertEquals(ReadResult(tuiLines(14..24) + "\nready:idle", true, "screen"), screen)
            val stitched = TerminalReadRpc.read(session, address, lines = Optional.Value(40u))
            assertEquals(ReadResult(tuiLines(1..24) + "\nready:idle", true, "stitched"), stitched)
            assertEquals(screen, TerminalReadRpc.read(session, address))

            TerminalKeysRpc.keys(session, listOf("q"), address)
            session.awaitFinished(address)
            val finished = TerminalReadRpc.read(session, address, lines = Optional.Value(40u))
            assertEquals(ReadResult(screen.text, false, "history"), finished)
        }

    @Test
    fun fullScreenReadDecodesFallbackReasonOrItsAbsence() =
        withReadCore { core, session ->
            val script = core.copyReadResource("terminal-read-tui.py")
            for (mode in listOf("no-mouse", "working", "blocked", "error")) {
                val address = session.startFullScreen(script, mode)
                val screen = session.awaitRead(address, "ready:$mode")
                assertEquals(ReadResult(tuiLines(14..24) + "\nready:$mode", true, "screen"), screen, mode)
                val why = if (mode == "no-mouse") OptionalNullable.Omitted else OptionalNullable.Value(mode)
                assertEquals(
                    screen.copy(complete = false, why = why),
                    TerminalReadRpc.read(session, address, lines = Optional.Value(40u)),
                    mode,
                )
            }
        }

    @Test
    fun largestLiveHistoryRequestDropsAvailableTextDespiteCompleteFlag() =
        withReadCore { _, session ->
            val address = session.startNumberedTerminal("live")
            session.awaitRead(address, "10")
            val all = ReadResult(numberedLines(1), true, "history")
            assertEquals(all, TerminalReadRpc.read(session, address, lines = Optional.Value(40u)))
            assertEquals(
                ReadResult(numberedLines(8), true, "history"),
                TerminalReadRpc.read(session, address, lines = Optional.Value(ULong.MAX_VALUE)),
            )
        }

    @Test
    fun readResolvesLocalAndAddedPeerTargetsAndPreservesText() =
        withTerminalPeers {
            val there = remote.startNumberedTerminal("shared", "peer/t1 parent=t2 λ")
            remote.awaitRead(there, "peer/t1 parent=t2 λ")
            assertReadError("not_found") { TerminalReadRpc.read(local, "shared") }
            val here = local.startNumberedTerminal("shared", "local")
            local.awaitRead(here, "local")

            val self = HelloRpc.result(local).core
            val screen = ReadResult(numberedLines(7, "local"), true, "screen")
            assertEquals(screen, TerminalReadRpc.read(local, "shared"))
            assertEquals(screen, TerminalReadRpc.read(local, "${self.id}/$here"))
            assertEquals(screen, TerminalReadRpc.read(local, "${self.name}/shared"))
            val history = ReadResult(numberedLines(5, "peer/t1 parent=t2 λ"), true, "history")
            assertEquals(history, TerminalReadRpc.read(remote, there, lines = Optional.Value(2u)))
            assertEquals(history, TerminalReadRpc.read(local, "$TERMINAL_PEER/$there", lines = Optional.Value(2u)))
            assertEquals(history, TerminalReadRpc.read(local, "$machineId/shared", lines = Optional.Value(2u)))

            assertReadError("machine_unknown") { TerminalReadRpc.read(local, "unknown/$here") }
            assertReadError("not_found") { TerminalReadRpc.read(local, "$TERMINAL_PEER/missing") }
            for (malformed in listOf("", "${self.id}/", "$TERMINAL_PEER/")) {
                assertReadError("invalid_params", -32602) { TerminalReadRpc.read(local, malformed) }
            }
        }

    @Test
    fun readBackToReversePeerRequiresAParentGrant() =
        withTerminalPeers {
            val parent = local.startNumberedTerminal("parent")
            local.awaitRead(parent, "10")
            val reverse = "${HelloRpc.result(local).core.id}/$parent"
            assertReadError("denied") { TerminalReadRpc.read(remote, reverse) }
            TerminalRunRpc.run(
                local,
                argv = Optional.Value(listOf("sleep", "60")),
                on = OptionalNullable.Value(TERMINAL_PEER),
                caller = OptionalNullable.Value(parent),
            )
            assertEquals(ReadResult(numberedLines(7), true, "screen"), TerminalReadRpc.read(remote, reverse))

            core.stopServer()
            withTimeout(10_000) {
                while (true) {
                    val failure = assertFailsWith<RpcException> { TerminalReadRpc.read(remote, reverse) }
                    if (failure.message.endsWith(" is not connected")) {
                        assertReadError("unavailable") { TerminalReadRpc.read(remote, reverse) }
                        break
                    }
                    delay(25)
                }
            }
        }

    @Test
    fun readReportsUnavailableAndIncompatibleAddedPeerThenRecovers() =
        withTerminalPeers {
            val there = remote.finishWithOutput("remote-retained")
            val target = "$TERMINAL_PEER/$there"
            val expected = ReadResult(numberedLines(7), true, "screen")
            assertEquals(expected, TerminalReadRpc.read(local, target))

            val mode = peer.scratch.resolve("route-mode")
            publishTerminalPeerMode(mode, "offline")
            peer.stopServer()
            awaitTerminalPeerState(local, "unreachable")
            assertReadError("unavailable") { TerminalReadRpc.read(local, target) }

            peer.startReplacement()
            publishTerminalPeerMode(mode, "generation")
            awaitTerminalPeerState(local, "needs_update")
            val incompatible = assertReadError("needs_update") { TerminalReadRpc.read(local, target) }
            assertTrue(incompatible.message.contains("another protocol generation"), incompatible.message)
            publishTerminalPeerMode(mode, "normal")
            awaitTerminalPeerState(local, "connected")
            assertEquals(expected, TerminalReadRpc.read(local, target))
        }

    @Test
    fun readTranslatesUnknownMethodFromConnectedPeer() =
        withReadCore { core, session ->
            val script = core.copyReadResource("doc-missing-peer.py")
            connectTerminalPeer(session, "python3 -I ${quotePeerCommand(script)}")
            val failure = assertReadError("needs_update") { TerminalReadRpc.read(session, "$TERMINAL_PEER/t1") }
            assertEquals("$TERMINAL_PEER's hc is older and has no terminal.read", failure.message)
            assertEquals(JsonPrimitive("hc machine update $TERMINAL_PEER"), failure.data?.jsonObject?.get("hint"))
        }

    private fun PinnedCoreFixture.copyReadResource(name: String): String {
        val script = scratch.resolve(name)
        checkNotNull(javaClass.getResourceAsStream("/$name")).use { Files.copy(it, script) }
        return script.toString()
    }
}

private fun withReadCore(test: suspend (PinnedCoreFixture, HerdrSession) -> Unit) =
    PinnedCoreFixture.start(mapOf("HC_QUIET_MS" to "0", "HC_STITCH_MS" to "8000")).use { core ->
        runBlocking {
            withTimeout(20_000) {
                core.withTerminalPeerSession { session -> test(core, session) }
            }
        }
    }

private fun PinnedCoreFixture.startReplacement() {
    connect().use { assertTrue(it.callJson(1, "hello", """{"generation":1}""").containsKey("result")) }
}

private suspend fun HerdrSession.startNumberedTerminal(
    name: String,
    last: String = "10",
    live: Boolean = true,
): String {
    val afterPrint = if (live) "read -r line" else ":"
    val command = """seq 1 9; printf %s "${'$'}1"; $afterPrint"""
    return TerminalRunRpc
        .run(
            this,
            argv = Optional.Value(listOf("sh", "-c", command, "read-test", last)),
            name = OptionalNullable.Value(name),
            size = OptionalNullable.Value(InitialSize(cols = 40u, rows = 4u)),
        ).address
}

private fun numberedLines(
    first: Int,
    last: String = "10",
): String = (first..9).joinToString("\n", postfix = "\n$last")

private suspend fun HerdrSession.finishWithOutput(name: String): String =
    startNumberedTerminal(name, live = false).also { awaitFinished(it) }

private suspend fun HerdrSession.startFullScreen(
    script: String,
    mode: String,
): String =
    TerminalRunRpc
        .run(
            this,
            argv = Optional.Value(listOf("python3", "-I", script, mode)),
            size = OptionalNullable.Value(InitialSize(cols = 40u, rows = 12u)),
        ).address

private fun tuiLines(lines: IntRange): String = lines.joinToString("\n") { "line ${it.toString().padStart(2, '0')}" }

private suspend fun HerdrSession.awaitFinished(address: String) {
    while (TerminalGetRpc.get(this, address).state != "finished") delay(25)
}

private suspend fun HerdrSession.awaitRead(
    address: String,
    marker: String,
): ReadResult {
    while (true) {
        val read = TerminalReadRpc.read(this, address)
        if (read.text.lines().lastOrNull() == marker) return read
        delay(25)
    }
}

private suspend fun assertReadError(
    kind: String,
    code: Int = -32000,
    action: suspend () -> Unit,
): RpcException {
    val failure = assertFailsWith<RpcException> { action() }
    assertEquals(code, failure.code, failure.message)
    assertEquals(JsonPrimitive(kind), failure.data?.jsonObject?.get("kind"), failure.message)
    return failure
}
