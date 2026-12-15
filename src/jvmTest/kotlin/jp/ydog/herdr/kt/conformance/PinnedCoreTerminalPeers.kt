package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.MachineListRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.assertEquals

internal const val TERMINAL_PEER = "terminal-peer"

internal class TerminalPeers(
    val core: PinnedCoreFixture,
    val peer: PinnedCoreFixture,
    val local: HerdrSession,
    val remote: HerdrSession,
    val machineId: String,
)

internal fun withTerminalPeers(test: suspend TerminalPeers.() -> Unit) =
    PinnedCoreFixture.start().use { peer ->
        PinnedCoreFixture.start(mapOf("HC_RECONNECT_MS" to "200")).use { core ->
            val route = core.scratch.resolve("peer-route")
            writeTerminalPeerRoute(route, peer)
            runBlocking {
                withTimeout(45_000) {
                    peer.withTerminalPeerSession { remote ->
                        core.withTerminalPeerSession { local ->
                            val machineId = connectTerminalPeer(local, quotePeerCommand(route.toString()))
                            TerminalPeers(core, peer, local, remote, machineId).test()
                        }
                    }
                }
            }
        }
    }

internal fun publishTerminalPeerMode(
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

private fun writeTerminalPeerRoute(
    route: Path,
    peer: PinnedCoreFixture,
) {
    val config = peer.transportConfig()
    val envNames = listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
    val exports = envNames.joinToString("\n") { "export $it=${quotePeerCommand(config.environment.getValue(it))}" }
    val wrongGeneration = """{"jsonrpc":"2.0","id":1,"method":"hello","params":{"generation":2}}"""
    Files.writeString(
        route,
        """#!/bin/sh
            |$exports
            |cd "${'$'}HOME"
            |mode=${quotePeerCommand(peer.scratch.resolve("route-mode").toString())}
            |case "${'$'}(test ! -f "${'$'}mode" || cat "${'$'}mode")" in
            |    offline) exit 255 ;;
            |    generation)
            |        IFS= read -r ignored || exit 255
            |        printf '%s\n' '$wrongGeneration' | ${quotePeerCommand(config.executable)} connect
            |        exit ${'$'}?
            |        ;;
            |esac
            |exec ${quotePeerCommand(config.executable)} connect
            |
        """.trimMargin(),
    )
    Files.setPosixFilePermissions(route, PosixFilePermissions.fromString("rwx------"))
}

internal fun quotePeerCommand(value: String) = "'${value.replace("'", "'\"'\"'")}'"

internal suspend fun PinnedCoreFixture.withTerminalPeerSession(test: suspend (HerdrSession) -> Unit) {
    val session = HerdrSession.connect(LocalProcessTransport.start(transportConfig()))
    try {
        test(session)
    } finally {
        session.close()
    }
}

internal suspend fun connectTerminalPeer(
    session: HerdrSession,
    via: String,
): String {
    val machine =
        MachineAddRpc.add(
            session,
            name = OptionalNullable.Value(TERMINAL_PEER),
            temporary = Optional.Value(true),
            via = OptionalNullable.Value(via),
        )
    assertEquals("connected", MachineConnectRpc.connect(session, machine.name).state)
    return machine.id
}

internal suspend fun awaitTerminalPeerState(
    session: HerdrSession,
    state: String,
) = withTimeout(15_000) {
    while (true) {
        val machine = MachineListRpc.list(session).machines.single()
        if (machine.state == state) break
        delay(25)
    }
}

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
