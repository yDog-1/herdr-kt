package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.MachineListRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PinnedCoreTerminalRmRoutingTest {
    @Test
    fun rmUsesBareLocalAndQualifiedPeerAddresses() =
        withRmPeers {
            val there = startWorker(remote)
            val name = "worker"
            val qualified = "$RM_PEER/$there"
            rmError("not_found") { TerminalRmRpc.rm(local, name) }
            rmError("live") { TerminalRmRpc.rm(local, "$machineId/$name") }
            rmError("invalid_params", -32602) { TerminalRmRpc.rm(local, "$RM_PEER/") }
            assertEquals("live", TerminalGetRpc.get(remote, there).state)

            val here = startWorker(local)
            assertEquals(there, here)
            assertEquals("finished", TerminalKillRpc.kill(local, here).state)
            assertEquals(here, TerminalRmRpc.rm(local, name).removed)
            assertEquals("live", TerminalGetRpc.get(remote, there).state)
            assertEquals("finished", TerminalKillRpc.kill(remote, there).state)
            assertEquals(qualified, TerminalRmRpc.rm(local, "$machineId/$name").removed)
            rmError("not_found") { TerminalRmRpc.rm(local, qualified) }
            rmError("not_found") { TerminalGetRpc.get(remote, there) }
        }

    @Test
    fun rmPreservesPeerPersistenceErrorAfterRemovingRecord() =
        withRmPeers {
            val address = startWorker(remote)
            assertEquals("finished", TerminalKillRpc.kill(remote, address).state)
            val qualified = "$RM_PEER/$address"
            peer.withBlockedTerminalSave {
                val failure = rmError("unavailable") { TerminalRmRpc.rm(local, qualified) }
                assertTrue(failure.message.startsWith("cannot save terminals:"), failure.message)
                rmError("not_found") { TerminalGetRpc.get(local, qualified) }
            }
        }

    @Test
    fun rmDeniesReverseOnlyPeerEvenAfterDisconnect() =
        withRmPeers {
            val target = startWorker(local)
            assertEquals("finished", TerminalKillRpc.kill(local, target).state)
            val reverse = "${HelloRpc.result(local).core.id}/$target"

            rmError("denied") { TerminalRmRpc.rm(remote, reverse) }
            assertEquals("finished", TerminalGetRpc.get(local, target).state)
            core.stopServer()
            withTimeout(10_000) {
                while (true) {
                    val failure = assertFailsWith<RpcException> { TerminalGetRpc.get(remote, reverse) }
                    if (failure.message.endsWith(" is not connected")) break
                    delay(25)
                }
            }
            rmError("denied") { TerminalRmRpc.rm(remote, reverse) }
        }

    @Test
    fun rmReportsUnavailableAndIncompatibleAddedMachine() =
        withRmPeers {
            val address = startWorker(remote)
            assertEquals("finished", TerminalKillRpc.kill(remote, address).state)
            val qualified = "$RM_PEER/$address"
            val mode = peer.scratch.resolve("route-mode")
            publishRmRouteMode(mode, "offline")
            peer.stopServer()
            awaitRmMachine(local, "unreachable")
            rmError("unavailable") { TerminalRmRpc.rm(local, qualified) }

            peer.connect().use { assertTrue(it.callJson(1, "hello", """{"generation":1}""").containsKey("result")) }
            publishRmRouteMode(mode, "generation")
            awaitRmMachine(local, "needs_update")
            rmError("needs_update") { TerminalRmRpc.rm(local, qualified) }

            publishRmRouteMode(mode, "normal")
            awaitRmMachine(local, "connected")
            assertEquals("finished", TerminalGetRpc.get(local, qualified).state)
            assertEquals(qualified, TerminalRmRpc.rm(local, qualified).removed)
        }

    @Test
    fun rmReportsNeedsUpdateWhenConnectedMachineLacksMethod() =
        PinnedCoreFixture.start().use { core ->
            val script = core.scratch.resolve("missing-method.py")
            checkNotNull(javaClass.getResourceAsStream("/doc-missing-peer.py")).use { Files.copy(it, script) }
            runBlocking {
                withTimeout(20_000) {
                    core.rmSession { local ->
                        addRmMachine(local, "python3 -I ${quote(script.toString())}")
                        val failure = rmError("needs_update") { TerminalRmRpc.rm(local, "$RM_PEER/t1") }
                        assertEquals("$RM_PEER's hc is older and has no terminal.rm", failure.message)
                        assertEquals(JsonPrimitive("hc machine update $RM_PEER"), failure.data?.jsonObject?.get("hint"))
                    }
                }
            }
        }
}

private const val RM_PEER = "rm-peer"

private class RmPeers(
    val core: PinnedCoreFixture,
    val peer: PinnedCoreFixture,
    val local: HerdrSession,
    val remote: HerdrSession,
    val machineId: String,
)

private fun withRmPeers(test: suspend RmPeers.() -> Unit) =
    PinnedCoreFixture.start().use { peer ->
        PinnedCoreFixture.start(mapOf("HC_RECONNECT_MS" to "200")).use { core ->
            val route = core.scratch.resolve("peer-route")
            writeRmRoute(route, peer)
            runBlocking {
                withTimeout(45_000) {
                    peer.rmSession { remote ->
                        core.rmSession { local ->
                            val machineId = addRmMachine(local, quote(route.toString()))
                            RmPeers(core, peer, local, remote, machineId).test()
                        }
                    }
                }
            }
        }
    }

private fun publishRmRouteMode(
    path: Path,
    mode: String,
) {
    val pending = Files.createTempFile(path.parent, "route-mode-", ".tmp")
    try {
        Files.writeString(pending, mode)
        Files.move(pending, path, ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(pending)
    }
}

private fun writeRmRoute(
    route: Path,
    peer: PinnedCoreFixture,
) {
    val config = peer.transportConfig()
    val envNames = listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
    val exports = envNames.joinToString("\n") { "export $it=${quote(config.environment.getValue(it))}" }
    val wrongGeneration = """{"jsonrpc":"2.0","id":1,"method":"hello","params":{"generation":2}}"""
    Files.writeString(
        route,
        """#!/bin/sh
            |$exports
            |cd "${'$'}HOME"
            |mode=${quote(peer.scratch.resolve("route-mode").toString())}
            |case "${'$'}(test ! -f "${'$'}mode" || cat "${'$'}mode")" in
            |    offline) exit 255 ;;
            |    generation)
            |        IFS= read -r ignored || exit 255
            |        printf '%s\n' '$wrongGeneration' | ${quote(config.executable)} connect
            |        exit ${'$'}?
            |        ;;
            |esac
            |exec ${quote(config.executable)} connect
            |
        """.trimMargin(),
    )
    Files.setPosixFilePermissions(route, PosixFilePermissions.fromString("rwx------"))
}

private fun quote(value: String) = "'${value.replace("'", "'\"'\"'")}'"

private suspend fun PinnedCoreFixture.rmSession(test: suspend (HerdrSession) -> Unit) {
    val session = HerdrSession.connect(LocalProcessTransport.start(transportConfig()))
    try {
        test(session)
    } finally {
        session.close()
    }
}

private suspend fun addRmMachine(
    session: HerdrSession,
    via: String,
): String {
    val machine =
        MachineAddRpc.add(
            session,
            name = OptionalNullable.Value(RM_PEER),
            temporary = Optional.Value(true),
            via = OptionalNullable.Value(via),
        )
    assertEquals("connected", MachineConnectRpc.connect(session, machine.name).state)
    return machine.id
}

private suspend fun awaitRmMachine(
    session: HerdrSession,
    state: String,
) = withTimeout(15_000) {
    while (true) {
        val machine = MachineListRpc.list(session).machines.single()
        if (machine.state == state) break
        delay(25)
    }
}

private suspend fun startWorker(session: HerdrSession): String =
    TerminalRunRpc
        .run(session, argv = Optional.Value(listOf("sleep", "60")), name = OptionalNullable.Value("worker"))
        .address

internal suspend fun PinnedCoreFixture.withBlockedTerminalSave(test: suspend () -> Unit) {
    val obstacle = documentStore.resolveSibling("terminals.tmp")
    withTimeout(5_000) {
        var blocked = false
        while (!blocked) {
            try {
                Files.createDirectory(obstacle)
                blocked = true
            } catch (_: FileAlreadyExistsException) {
                delay(20)
            }
        }
        try {
            test()
        } finally {
            Files.delete(obstacle)
        }
    }
}

private suspend fun rmError(
    kind: String,
    code: Int = -32000,
    test: suspend () -> Unit,
): RpcException {
    val failure = assertFailsWith<RpcException> { test() }
    assertEquals(code, failure.code, failure.message)
    assertEquals(JsonPrimitive(kind), failure.data?.jsonObject?.get("kind"), failure.message)
    return failure
}
