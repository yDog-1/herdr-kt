package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.HolderInfo
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeepRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreTerminalKeepOutcomesTest {
    @Test
    fun keepResolvesLocalNamesAndRejectsMalformedTargets() =
        withKeepCore { _, session ->
            val address = session.startWorker()
            val self = HelloRpc.result(session).core
            val pid = assertIs<OptionalNullable.Value<UInt>>(TerminalGetRpc.get(session, address).pid)
            val enabled = TerminalKeepRpc.keep(session, true, "${self.id}/worker")
            assertEquals(address, enabled.address)
            assertEquals(OptionalNullable.Value("worker"), enabled.name)
            assertEquals("live", enabled.state)
            assertEquals(pid, enabled.pid)
            assertEquals(Optional.Value(true), enabled.keep)

            for (target in listOf("", "${self.id}/", "${self.name}/nested/$address")) {
                keepError("invalid_params", -32602) { TerminalKeepRpc.keep(session, false, target) }
            }
            keepError("machine_unknown") { TerminalKeepRpc.keep(session, false, "no-such-machine/$address") }
            assertEquals(Optional.Value(true), TerminalGetRpc.get(session, "worker").keep)

            val disabled = TerminalKeepRpc.keep(session, false, "${self.name}/$address")
            assertEquals(address, disabled.address)
            assertEquals("live", disabled.state)
            assertEquals(pid, disabled.pid)
            assertEquals(Optional.Value(false), disabled.keep)
        }

    @Test
    fun keepOffFinishesParkedRecordAndHonorsAutoRemoval() {
        PinnedCoreFixture.start().use { core ->
            blockRecovery(core)
            runBlocking {
                withTimeout(35_000) {
                    val (address, autoRemove) =
                        core.withKeepSession { session ->
                            val retained = session.startWorker()
                            val ephemeral = session.startWorker(name = "ephemeral", rm = true)
                            for (target in listOf(retained, ephemeral)) {
                                assertEquals(Optional.Value(true), TerminalKeepRpc.keep(session, true, target).keep)
                            }
                            retained to ephemeral
                        }
                    core.stopServer()
                    core.withKeepSession { session ->
                        val parked = TerminalGetRpc.get(session, address)
                        assertParked(parked, "server_stop")
                        val stillParked = TerminalKeepRpc.keep(session, true, address)
                        assertEquals(address, stillParked.address)
                        assertParked(stillParked, "server_stop")
                        assertFinished(TerminalKeepRpc.keep(session, false, address), address, "server_stop")
                        assertParked(TerminalGetRpc.get(session, autoRemove), "server_stop")
                        val removed = keepError("not_found") { TerminalKeepRpc.keep(session, false, autoRemove) }
                        assertEquals("$autoRemove was removed", removed.message)
                        keepError("not_found") { TerminalGetRpc.get(session, autoRemove) }
                    }
                    core.stopServer()
                    core.withKeepSession { session ->
                        assertFinished(TerminalGetRpc.get(session, address), address, "server_stop")
                        keepError("invalid_params", -32602) { TerminalKeepRpc.keep(session, true, address) }
                        keepError("not_found") { TerminalGetRpc.get(session, autoRemove) }
                    }
                }
            }
        }
    }

    @Test
    fun routedKeepOffReturnsFinishedRecordAfterHolderLoss() =
        withTerminalPeers {
            blockRecovery(peer)
            val address = remote.startWorker()
            val qualified = "$TERMINAL_PEER/$address"
            assertEquals(Optional.Value(true), TerminalKeepRpc.keep(local, true, qualified).keep)
            val status = ServerStatusRpc.status(remote)
            val holder = assertIs<OptionalNullable.Value<HolderInfo>>(status.holder).value
            val process = assertNotNull(ProcessHandle.of(holder.pid.toLong()).orElse(null))
            assertTrue(process.destroyForcibly(), "could not stop fixture holder ${holder.pid}")

            val lost =
                withTimeout(5_000) {
                    var record = TerminalGetRpc.get(remote, address)
                    while (record.reason != OptionalNullable.Value("holder_lost")) {
                        delay(25)
                        record = TerminalGetRpc.get(remote, address)
                    }
                    record
                }
            assertParked(lost, "holder_lost")
            assertFinished(TerminalKeepRpc.keep(local, false, qualified), qualified, "holder_lost")
            assertFinished(TerminalGetRpc.get(remote, address), address, "holder_lost")
        }

    @Test
    fun routedKeepTargetsThePeerAndRewritesAddressLikeLabelsInItsReply() =
        withTerminalPeers {
            val parent = remote.startWorker(name = "parent")
            val labels = mapOf("address" to "literal", "parent" to "non-address", "team" to "control")
            val there = remote.startWorker(parent = OptionalNullable.Value(parent), labels = labels)
            val qualified = "$TERMINAL_PEER/$there"
            keepError("not_found") { TerminalKeepRpc.keep(local, true, "worker") }
            keepError("not_found") { TerminalKeepRpc.keep(local, true, "$TERMINAL_PEER/missing") }
            keepError("invalid_params", -32602) { TerminalKeepRpc.keep(local, true, "$TERMINAL_PEER/") }
            assertEquals(Optional.Value(false), TerminalGetRpc.get(remote, there).keep)

            val here = local.startWorker()
            val original = TerminalGetRpc.get(remote, there)
            val enabled = TerminalKeepRpc.keep(local, true, "$machineId/worker")
            assertEquals(qualified, enabled.address)
            assertEquals(OptionalNullable.Value("$TERMINAL_PEER/$parent"), enabled.parent)
            assertEquals(
                mapOf(
                    "address" to "$TERMINAL_PEER/literal",
                    "parent" to "$TERMINAL_PEER/non-address",
                    "team" to "control",
                ),
                enabled.labels,
            )
            assertEquals("live", enabled.state)
            assertEquals(original.pid, enabled.pid)
            assertEquals(Optional.Value(true), enabled.keep)
            val stored = TerminalGetRpc.get(remote, there)
            assertEquals(labels, stored.labels)
            assertEquals(OptionalNullable.Value(parent), stored.parent)
            assertEquals(Optional.Value(true), stored.keep)
            assertEquals(Optional.Value(false), TerminalGetRpc.get(local, here).keep)

            val disabled = TerminalKeepRpc.keep(local, false, qualified)
            assertEquals(qualified, disabled.address)
            assertEquals("live", disabled.state)
            assertEquals(original.pid, disabled.pid)
            assertEquals(Optional.Value(false), disabled.keep)
            assertEquals(Optional.Value(false), TerminalGetRpc.get(remote, there).keep)
            TerminalKillRpc.kill(remote, there)
            keepError("invalid_params", -32602) { TerminalKeepRpc.keep(local, true, qualified) }
        }

    @Test
    fun keepReportsLocalAndForwardedSaveFailuresAfterChangingTheFlag() =
        withTerminalPeers {
            val here = local.startWorker()
            val there = remote.startWorker()
            val qualified = "$TERMINAL_PEER/$there"
            core.withBlockedTerminalSave {
                assertSaveFailure { TerminalKeepRpc.keep(local, true, here) }
                assertEquals(Optional.Value(true), TerminalGetRpc.get(local, here).keep)
            }
            peer.withBlockedTerminalSave {
                assertSaveFailure { TerminalKeepRpc.keep(local, true, qualified) }
                assertEquals(Optional.Value(true), TerminalGetRpc.get(remote, there).keep)
            }
            assertEquals(Optional.Value(false), TerminalKeepRpc.keep(local, false, qualified).keep)
            assertEquals(Optional.Value(false), TerminalGetRpc.get(remote, there).keep)
        }

    @Test
    fun keepDeniesReverseOnlyPeerEvenAfterDisconnect() =
        withTerminalPeers {
            val address = local.startWorker()
            val reverse = "${HelloRpc.result(local).core.id}/$address"
            keepError("denied") { TerminalKeepRpc.keep(remote, true, reverse) }
            assertEquals(Optional.Value(false), TerminalGetRpc.get(local, address).keep)

            core.stopServer()
            withTimeout(10_000) {
                while (true) {
                    val failure = assertFailsWith<RpcException> { TerminalGetRpc.get(remote, reverse) }
                    if (failure.message.endsWith(" is not connected")) break
                    delay(25)
                }
            }
            keepError("denied") { TerminalKeepRpc.keep(remote, true, reverse) }
        }

    @Test
    fun keepReportsUnavailableAndIncompatibleAddedMachine() =
        withTerminalPeers {
            blockRecovery(peer)
            val address = remote.startWorker()
            val qualified = "$TERMINAL_PEER/$address"
            assertEquals(Optional.Value(true), TerminalKeepRpc.keep(local, true, qualified).keep)

            val mode = peer.scratch.resolve("route-mode")
            publishTerminalPeerMode(mode, "offline")
            peer.stopServer()
            awaitTerminalPeerState(local, "unreachable")
            keepError("unavailable") { TerminalKeepRpc.keep(local, false, qualified) }

            peer.withKeepSession { replacement ->
                publishTerminalPeerMode(mode, "generation")
                awaitTerminalPeerState(local, "needs_update")
                val failure = keepError("needs_update") { TerminalKeepRpc.keep(local, false, qualified) }
                assertTrue(failure.message.contains("another protocol generation"), failure.message)
                assertParked(TerminalGetRpc.get(replacement, address), "server_stop")
            }

            publishTerminalPeerMode(mode, "normal")
            awaitTerminalPeerState(local, "connected")
            assertFinished(TerminalKeepRpc.keep(local, false, qualified), qualified, "server_stop")
        }

    @Test
    fun keepReportsNeedsUpdateWhenConnectedPeerLacksMethod() =
        withKeepCore { core, session ->
            val script = core.scratch.resolve("missing-method.py")
            checkNotNull(javaClass.getResourceAsStream("/doc-missing-peer.py")).use { Files.copy(it, script) }
            connectTerminalPeer(session, "python3 -I ${quotePeerCommand(script.toString())}")
            val failure = keepError("needs_update") { TerminalKeepRpc.keep(session, true, "$TERMINAL_PEER/t1") }
            assertEquals("$TERMINAL_PEER's hc is older and has no terminal.keep", failure.message)
            assertEquals(JsonPrimitive("hc machine update $TERMINAL_PEER"), failure.data?.jsonObject?.get("hint"))
        }
}

private fun withKeepCore(test: suspend (PinnedCoreFixture, HerdrSession) -> Unit) =
    PinnedCoreFixture.start().use { core ->
        runBlocking {
            withTimeout(20_000) {
                core.withKeepSession { session -> test(core, session) }
            }
        }
    }

private suspend fun <T> PinnedCoreFixture.withKeepSession(test: suspend (HerdrSession) -> T): T {
    val session = HerdrSession.connect(connectTransport())
    try {
        return test(session)
    } finally {
        session.close()
    }
}

private fun blockRecovery(core: PinnedCoreFixture) {
    val dir = Files.createDirectories(core.scratch.resolve("config/herdr-core"))
    val pending = Files.createTempFile(dir, "config-", ".tmp")
    try {
        Files.writeString(pending, "shell = []\n")
        Files.move(pending, dir.resolve("config.toml"), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(pending)
    }
}

private suspend fun HerdrSession.startWorker(
    name: String = "worker",
    rm: Boolean = false,
    parent: OptionalNullable<String> = OptionalNullable.Omitted,
    labels: Map<String, String> = emptyMap(),
): String =
    TerminalRunRpc
        .run(
            this,
            argv = Optional.Value(listOf("sleep", "60")),
            labels = Optional.Value(labels),
            name = OptionalNullable.Value(name),
            parent = parent,
            rm = Optional.Value(rm),
        ).address

private fun assertParked(
    record: Terminal,
    cause: String,
) {
    assertEquals("live", record.state)
    assertEquals(Optional.Value(true), record.keep)
    assertEquals(OptionalNullable.Null, record.pid)
    assertEquals(OptionalNullable.Null, record.finishedMs)
    assertEquals(OptionalNullable.Value(cause), record.reason)
}

private fun assertFinished(
    record: Terminal,
    address: String,
    cause: String,
) {
    assertEquals(address, record.address)
    assertEquals("finished", record.state)
    assertEquals(Optional.Value(false), record.keep)
    assertEquals(OptionalNullable.Null, record.pid)
    assertEquals(OptionalNullable.Null, record.exitCode)
    assertEquals(OptionalNullable.Null, record.signal)
    assertEquals(OptionalNullable.Value(cause), record.reason)
    assertTrue(assertIs<OptionalNullable.Value<ULong>>(record.finishedMs).value >= record.createdMs)
}

private suspend fun assertSaveFailure(action: suspend () -> Unit) {
    val failure = keepError("unavailable", action = action)
    assertTrue(failure.message.startsWith("cannot save terminals:"), failure.message)
    assertTrue(failure.message.endsWith("the operation may already have completed"), failure.message)
    assertEquals(JsonPrimitive("check the terminal and disk before retrying"), failure.data?.jsonObject?.get("hint"))
}

private suspend fun keepError(
    kind: String,
    code: Int = -32000,
    action: suspend () -> Unit,
): RpcException {
    val failure = assertFailsWith<RpcException> { action() }
    assertEquals(code, failure.code, failure.message)
    assertEquals(JsonPrimitive(kind), failure.data?.jsonObject?.get("kind"), failure.message)
    return failure
}
