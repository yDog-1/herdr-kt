package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Children
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRmRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerStopRpc
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PinnedCoreTerminalKillOutcomesTest {
    @Test
    fun killResolvesLocalSelectorsAndReturnsAlreadyFinishedRecord() =
        withKillCore { core ->
            core.withKillSession { session ->
                val self = HelloRpc.result(session).core
                for (target in listOf("", "${self.id}/", "${self.name}/nested/t1")) {
                    killError("invalid_params", -32602) { TerminalKillRpc.kill(session, target) }
                }
                for (target in listOf("no-such-machine/t1", "/t1")) {
                    killError("machine_unknown") { TerminalKillRpc.kill(session, target) }
                }
                killError("not_found") { TerminalKillRpc.kill(session, "missing") }

                val old =
                    TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", "exit 7"))).address
                assertTrue(TerminalWaitRpc.wait(session, terminal = OptionalNullable.Value(old)).ended)
                val exited = TerminalGetRpc.get(session, old)
                assertEquals("finished", exited.state)
                assertEquals(OptionalNullable.Value("exited"), exited.reason)
                assertEquals(OptionalNullable.Value(7), exited.exitCode)
                assertEquals(OptionalNullable.Null, exited.signal)
                assertEquals(exited, TerminalKillRpc.kill(session, "${self.name}/$old"))

                val active = session.startWorker(name = "worker")
                val killed = TerminalKillRpc.kill(session, "${self.id}/worker")
                assertKilled(killed, active, OptionalNullable.Value(1))
                assertEquals(killed, TerminalKillRpc.kill(session, "worker"))
            }
        }

    @Test
    fun killReportsTermAndHandledHangupExitCode() =
        withKillCore { core ->
            core.withKillSession { session ->
                suspend fun launch(
                    marker: String,
                    setup: String,
                ): String {
                    val ready = core.scratch.resolve(marker)
                    val argv = listOf("sh", "-c", setup, "worker", ready.toString())
                    val address = TerminalRunRpc.run(session, argv = Optional.Value(argv)).address
                    withTimeout(5_000) {
                        while (!Files.isDirectory(ready)) delay(20)
                    }
                    assertEquals("live", TerminalGetRpc.get(session, address).state)
                    return address
                }

                val ignore = launch("ready-to-ignore", "trap '' HUP; mkdir \"\$1\" && exec sleep 60")
                assertKilled(TerminalKillRpc.kill(session, ignore), ignore, OptionalNullable.Value(15))
                val handle = launch("ready-to-handle", "trap 'exit 23' HUP; mkdir \"\$1\" && read -r unused")
                assertKilled(
                    TerminalKillRpc.kill(session, handle),
                    handle,
                    OptionalNullable.Null,
                    exitCode = OptionalNullable.Value(23),
                )
            }
        }

    @Test
    fun onlyTheParentCallerAcknowledgesTheExitCausedByKill() =
        withKillCore { core ->
            core.withKillSession { session ->
                val parent = session.startWorker()
                val seen = session.startWorker(parent = OptionalNullable.Value(parent))
                val unseen = session.startWorker(parent = OptionalNullable.Value(parent))
                val byParent = TerminalKillRpc.kill(session, seen, OptionalNullable.Value(parent))
                val bySibling = TerminalKillRpc.kill(session, unseen, OptionalNullable.Value(seen))
                assertKilled(byParent, seen, OptionalNullable.Value(1))
                assertKilled(bySibling, unseen, OptionalNullable.Value(1))

                val news =
                    TerminalWaitRpc.wait(
                        session,
                        caller = OptionalNullable.Value(parent),
                        children = OptionalNullable.Value(Children.Any),
                        timeout = OptionalNullable.Value(2.0),
                    )
                assertEquals("children", news.reason)
                assertEquals(listOf(unseen), news.children.map { it.terminal })
            }
        }

    @Test
    fun routedKillTargetsThePeerAndRewritesAddressLikeLabelsInItsReply() =
        withTerminalPeers {
            val parent = remote.startWorker()
            val labels = mapOf("address" to "literal", "parent" to "non-address", "team" to "control")
            val there = remote.startWorker(name = "worker", parent = OptionalNullable.Value(parent), labels = labels)
            val qualified = "$TERMINAL_PEER/$there"
            killError("not_found") { TerminalKillRpc.kill(local, "worker") }
            killError("not_found") { TerminalKillRpc.kill(local, "$TERMINAL_PEER/missing") }
            killError("invalid_params", -32602) { TerminalKillRpc.kill(local, "$TERMINAL_PEER/") }
            assertEquals("live", TerminalGetRpc.get(remote, there).state)

            val here = local.startWorker(name = "worker")
            val routed = TerminalKillRpc.kill(local, "$machineId/worker")
            assertKilled(routed, qualified, OptionalNullable.Value(1))
            assertEquals(OptionalNullable.Value("$TERMINAL_PEER/$parent"), routed.parent)
            assertEquals(
                mapOf(
                    "address" to "$TERMINAL_PEER/literal",
                    "parent" to "$TERMINAL_PEER/non-address",
                    "team" to "control",
                ),
                routed.labels,
            )
            val stored = TerminalGetRpc.get(remote, there)
            assertEquals(OptionalNullable.Value(parent), stored.parent)
            assertEquals(labels, stored.labels)
            assertEquals(stored.copy(address = qualified, parent = routed.parent, labels = routed.labels), routed)
            assertEquals(routed, TerminalKillRpc.kill(local, qualified))
            assertEquals("live", TerminalGetRpc.get(local, here).state)
        }

    @Test
    fun killOfAutoRemovingTerminalReturnsNotFoundAfterRemovingIt() =
        withKillCore { core ->
            core.withKillSession { session ->
                val address = session.startWorker(rm = true)
                assertEquals("live", TerminalGetRpc.get(session, address).state)
                val removed = killError("not_found") { TerminalKillRpc.kill(session, address) }
                assertEquals("$address was removed", removed.message)
                killError("not_found") { TerminalGetRpc.get(session, address) }
            }
        }

    @Test
    fun killReportsLocalAndForwardedSaveFailuresAfterFinishing() =
        withTerminalPeers {
            val here = local.startWorker()
            val there = remote.startWorker()
            core.withBlockedTerminalSave {
                assertSaveFailure { TerminalKillRpc.kill(local, here) }
                assertKilled(TerminalGetRpc.get(local, here), here, OptionalNullable.Value(1))
            }
            peer.withBlockedTerminalSave {
                assertSaveFailure { TerminalKillRpc.kill(local, "$TERMINAL_PEER/$there") }
                assertKilled(TerminalGetRpc.get(remote, there), there, OptionalNullable.Value(1))
            }
        }

    @Test
    fun killDeniesReverseOnlyPeerBeforeAndAfterDisconnect() =
        withTerminalPeers {
            val address = local.startWorker()
            val target = "${HelloRpc.result(local).core.id}/$address"
            killError("denied") { TerminalKillRpc.kill(remote, target) }
            assertEquals(TERMINAL_PEER, MachineRmRpc.rm(local, TERMINAL_PEER).removed)
            withTimeout(10_000) {
                while (true) {
                    val failure = assertFailsWith<RpcException> { TerminalGetRpc.get(remote, target) }
                    if (failure.message.endsWith(" is not connected")) break
                    delay(25)
                }
            }
            killError("denied") { TerminalKillRpc.kill(remote, target) }
            assertEquals("live", TerminalGetRpc.get(local, address).state)
        }

    @Test
    fun killReportsUnavailableAndIncompatiblePeerThenFinishesItsParkedRecord() =
        withTerminalPeers {
            val address = remote.startWorker(keep = true)
            val qualified = "$TERMINAL_PEER/$address"
            val configDir = Files.createDirectories(peer.scratch.resolve("config/herdr-core"))
            publishTerminalPeerMode(configDir.resolve("config.toml"), "shell = []\n")
            val mode = peer.scratch.resolve("route-mode")
            publishTerminalPeerMode(mode, "offline")
            val caller = peer.connectTransport()
            peer.withKillSession(caller) {
                assertTrue(ServerStopRpc.stop(it).stopped)
                assertEquals(0, caller.awaitExit())
            }

            peer.withKillSession { replacement ->
                awaitTerminalPeerState(local, "unreachable")
                val offline = killError("unavailable") { TerminalKillRpc.kill(local, qualified) }
                assertTrue(offline.message.startsWith("$TERMINAL_PEER is unreachable:"), offline.message)
                publishTerminalPeerMode(mode, "generation")
                awaitTerminalPeerState(local, "needs_update")
                val incompatible = killError("needs_update") { TerminalKillRpc.kill(local, qualified) }
                assertTrue(incompatible.message.contains("another protocol generation"), incompatible.message)
                val parked = TerminalGetRpc.get(replacement, address)
                assertEquals("live", parked.state)
                assertEquals(Optional.Value(true), parked.keep)
                assertEquals(OptionalNullable.Null, parked.pid)
                assertEquals(OptionalNullable.Value("server_stop"), parked.reason)

                publishTerminalPeerMode(mode, "normal")
                awaitTerminalPeerState(local, "connected")
                val killed = TerminalKillRpc.kill(local, qualified)
                assertKilled(killed, qualified, OptionalNullable.Null)
                assertEquals(OptionalNullable.Null, killed.pid)
                assertEquals(Optional.Value(true), killed.keep)
                assertEquals(killed.copy(address = address), TerminalGetRpc.get(replacement, address))
            }
        }

    @Test
    fun killReportsNeedsUpdateWhenConnectedPeerLacksMethod() =
        withKillCore { core ->
            val script = core.scratch.resolve("missing-method.py")
            checkNotNull(javaClass.getResourceAsStream("/doc-missing-peer.py")).use { Files.copy(it, script) }
            core.withKillSession { session ->
                connectTerminalPeer(session, "python3 -I ${quotePeerCommand(script.toString())}")
                val failure = killError("needs_update") { TerminalKillRpc.kill(session, "$TERMINAL_PEER/t1") }
                assertEquals("$TERMINAL_PEER's hc is older and has no terminal.kill", failure.message)
                assertEquals(JsonPrimitive("hc machine update $TERMINAL_PEER"), failure.data?.jsonObject?.get("hint"))
                awaitTerminalPeerState(session, "connected")
            }
        }
}

private fun withKillCore(test: suspend (PinnedCoreFixture) -> Unit) =
    PinnedCoreFixture.start().use { core ->
        runBlocking { withTimeout(20_000) { test(core) } }
    }

private suspend fun PinnedCoreFixture.withKillSession(
    transport: LocalProcessTransport = connectTransport(),
    test: suspend (HerdrSession) -> Unit,
) {
    val session = HerdrSession.connect(transport)
    try {
        test(session)
    } finally {
        session.close()
    }
}

private suspend fun HerdrSession.startWorker(
    name: String? = null,
    parent: OptionalNullable<String> = OptionalNullable.Omitted,
    labels: Map<String, String> = emptyMap(),
    rm: Boolean = false,
    keep: Boolean = false,
): String =
    TerminalRunRpc
        .run(
            this,
            argv = Optional.Value(listOf("sleep", "60")),
            name = name?.let { OptionalNullable.Value(it) } ?: OptionalNullable.Omitted,
            parent = parent,
            labels = Optional.Value(labels),
            noNotify = Optional.Value(true),
            rm = Optional.Value(rm),
            keep = Optional.Value(keep),
        ).address

private fun assertKilled(
    record: Terminal,
    address: String,
    signal: OptionalNullable<Int>,
    exitCode: OptionalNullable<Int> = OptionalNullable.Null,
) {
    assertEquals(address, record.address)
    assertEquals("finished", record.state)
    assertEquals(OptionalNullable.Value("killed"), record.reason)
    assertEquals(signal, record.signal)
    assertEquals(exitCode, record.exitCode)
    assertTrue(assertIs<OptionalNullable.Value<ULong>>(record.finishedMs).value >= record.createdMs)
}

private suspend fun assertSaveFailure(action: suspend () -> Unit) {
    val failure = killError("unavailable", action = action)
    assertTrue(failure.message.startsWith("cannot save terminals:"), failure.message)
    assertTrue(failure.message.endsWith("the operation may already have completed"), failure.message)
    assertEquals(JsonPrimitive("check the terminal and disk before retrying"), failure.data?.jsonObject?.get("hint"))
}

private suspend fun killError(
    kind: String,
    code: Int = -32000,
    action: suspend () -> Unit,
): RpcException {
    val failure = assertFailsWith<RpcException> { action() }
    assertEquals(code, failure.code, failure.message)
    assertEquals(JsonPrimitive(kind), failure.data?.jsonObject?.get("kind"), failure.message)
    return failure
}
