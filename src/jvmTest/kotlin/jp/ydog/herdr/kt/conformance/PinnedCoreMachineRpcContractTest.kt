package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.protocol.JsonLineLimits
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.Machine
import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.MachineExecRpc
import jp.ydog.herdr.kt.rpc.generated.MachineListRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRenameRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRmRpc
import jp.ydog.herdr.kt.rpc.generated.MachineView
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.RpcOutcomeUnknownException
import jp.ydog.herdr.kt.session.SessionLimits
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreMachineRpcContractTest {
    @Test
    fun machineAddProbesAndPersistsPeer() =
        withPair { pair, local, remote ->
            pair.rejectBadAdds(local)
            val expected = HelloRpc.result(remote)
            val added = MachineAddRpc.add(local, target = present("fixture@127.0.0.1:2222"))
            assertEquals("127.0.0.1", added.name)
            assertEquals("ssh://fixture@127.0.0.1:2222", added.target)
            assertEquals(Optional.Value(false), added.via)
            assertEquals(Optional.Value(false), added.temporary)
            assertEquals(OptionalNullable.Null, added.session)
            assertEquals(expected.core.id, added.id)
            assertEquals(expected.core.name, added.host)
            assertEquals(expected.version, added.version)
            assertEquals(expected.keepsRunningAfterLogout, added.keepsRunningAfterLogout)
            assertEquals(expected.logoutLingerUser, added.logoutLingerUser)
            assertRpcError("name_taken") {
                MachineAddRpc.add(local, name = present(added.name), via = present(pair.route.toString()))
            }
            assertRpcError("already_added") { pair.addVia(local) }
            assertProfile(added, MachineListRpc.list(local).machines.single())
            pair.core.restart { restarted ->
                val connected = MachineConnectRpc.connect(restarted, added.name)
                assertProfile(added, connected)
                assertEquals("connected", connected.state)
                MachineRmRpc.rm(restarted, added.name)
                val via = pair.addVia(restarted)
                assertEquals(
                    added.copy(
                        name = ALIAS,
                        target = pair.route.toString(),
                        session = present(pair.peerSession),
                        temporary = Optional.Value(true),
                        via = Optional.Value(true),
                    ),
                    via,
                )
            }
        }

    @Test
    fun machineConnectReportsOutageAndRedials() =
        withPair { pair, local, _ ->
            assertRpcError("machine_unknown") { MachineConnectRpc.connect(local, "missing") }
            val added = pair.addVia(local)
            assertEquals("connected", MachineConnectRpc.connect(local, ALIAS).state)
            Files.writeString(pair.offline, "offline")
            pair.peer.stopServer()
            awaitCondition {
                MachineListRpc
                    .list(local)
                    .machines
                    .single()
                    .state == "unreachable"
            }
            val down = MachineConnectRpc.connect(local, ALIAS)
            assertProfile(added, down)
            assertEquals("unreachable", down.state)
            assertTrue(assertIs<OptionalNullable.Value<ULong>>(down.sinceMs).value > 0u)
            assertTrue(assertIs<OptionalNullable.Value<String>>(down.why).value.contains("fixture peer offline"))
            assertRpcError("unavailable") {
                MachineExecRpc.exec(local, line = present("printf x"), on = present(ALIAS))
            }
            Files.writeString(pair.offline, "login")
            assertEquals("needs_login", MachineConnectRpc.connect(local, ALIAS).state)
            pair.peer.startDaemon()
            Files.delete(pair.offline)
            val connected = MachineConnectRpc.connect(local, ALIAS)
            assertEquals("connected", connected.state)
            assertEquals(OptionalNullable.Omitted, connected.sinceMs)
            assertEquals(OptionalNullable.Omitted, connected.why)
            assertProfile(added, connected)
            assertEquals("eA==", MachineExecRpc.exec(local, line = present("printf x"), on = present(ALIAS)).stdout)
        }

    @Test
    fun machineListShowsProfilesAndLineState() =
        withPair { pair, local, remote ->
            assertEquals(emptyList(), MachineListRpc.list(local).machines)
            val added = pair.addVia(local)
            assertEquals(present(pair.peerSession), added.session)
            assertEquals(Optional.Value(true), added.via)
            assertEquals(Optional.Value(true), added.temporary)
            assertEquals(pair.route.toString(), added.target)
            assertEquals(HelloRpc.result(remote).core.id, added.id)
            awaitCondition {
                MachineListRpc
                    .list(local)
                    .machines
                    .single()
                    .state == "connected"
            }
            val connected = MachineListRpc.list(local).machines.single()
            assertProfile(added, connected)
            assertEquals(OptionalNullable.Omitted, connected.sinceMs)
            assertEquals(OptionalNullable.Omitted, connected.why)
            Files.writeString(pair.offline, "login")
            pair.peer.stopServer()
            awaitCondition {
                MachineListRpc
                    .list(local)
                    .machines
                    .single()
                    .state == "needs_login"
            }
            val needsLogin = MachineListRpc.list(local).machines.single()
            assertProfile(added, needsLogin)
            assertTrue(assertIs<OptionalNullable.Value<ULong>>(needsLogin.sinceMs).value > 0u)
            assertEquals(OptionalNullable.Omitted, needsLogin.why)
            assertEquals(ALIAS, MachineRmRpc.rm(local, ALIAS).removed)
            assertEquals(emptyList(), MachineListRpc.list(local).machines)
        }

    @Test
    fun machineRenameMovesRoutingAndPersistsAlias() =
        withPair { pair, local, remote ->
            val added = pair.addVia(local)
            val terminal = TerminalRunRpc.run(remote, argv = args("sleep", "60")).address
            val old = "$ALIAS/$terminal"
            val newName = "r".repeat(32)
            val renamedAddress = "$newName/$terminal"
            awaitCondition { old in addresses(local) }
            assertRpcError("machine_unknown") { MachineRenameRpc.rename(local, "missing", newName) }
            assertRpcError("invalid_params", -32602) { MachineRenameRpc.rename(local, ALIAS, "$newName-r") }
            assertRpcError("name_taken") { MachineRenameRpc.rename(local, ALIAS, HelloRpc.result(local).core.name) }
            assertEquals(added, MachineRenameRpc.rename(local, ALIAS, ALIAS))
            assertEquals(listOf(old), addresses(local))
            val renamed = MachineRenameRpc.rename(local, ALIAS, newName)
            assertEquals(added.copy(name = newName), renamed)
            assertEquals(listOf(renamedAddress), addresses(local))
            assertEquals(renamedAddress, TerminalGetRpc.get(local, renamedAddress).address)
            assertRpcError("machine_unknown") { TerminalGetRpc.get(local, old) }
            assertEquals(terminal, TerminalGetRpc.get(remote, terminal).address)
            pair.core.restart { restarted ->
                assertProfile(renamed, MachineConnectRpc.connect(restarted, newName))
                assertRpcError("machine_unknown") { MachineConnectRpc.connect(restarted, ALIAS) }
                awaitCondition { renamedAddress in addresses(restarted) }
            }
        }

    @Test
    fun machineRmForgetsRoutesButKeepsPeerTerminal() =
        withPair { pair, local, remote ->
            pair.addVia(local)
            val terminal = TerminalRunRpc.run(remote, argv = args("sleep", "60")).address
            val address = "$ALIAS/$terminal"
            awaitCondition { address in addresses(local) }
            assertRpcError("machine_unknown") { MachineRmRpc.rm(local, terminal) }
            assertEquals(listOf(address), addresses(local))
            assertEquals(ALIAS, MachineRmRpc.rm(local, ALIAS).removed)
            assertTrue(MachineListRpc.list(local).machines.isEmpty())
            assertTrue(addresses(local).isEmpty())
            assertEquals("live", TerminalGetRpc.get(remote, terminal).state)
            assertRpcError("machine_unknown") { MachineRmRpc.rm(local, ALIAS) }
            assertRpcError("machine_unknown") { TerminalGetRpc.get(local, address) }
            pair.core.restart { restarted ->
                assertTrue(MachineListRpc.list(restarted).machines.isEmpty())
                assertRpcError("machine_unknown") { MachineConnectRpc.connect(restarted, ALIAS) }
            }
        }

    @Test
    fun machineExecRoutesCapturesAndReportsErrors() =
        withPair { pair, local, _ ->
            pair.addVia(local)
            val home = pair.peer.scratch.resolve("home")
            val localPwd = MachineExecRpc.exec(local, argv = args("pwd"), cwd = OptionalNullable.Null)
            assertEquals("${pair.core.scratch}\n", decodedText(localPwd.stdout))
            val remotePwd = MachineExecRpc.exec(local, argv = args("pwd"), on = present(ALIAS))
            assertEquals("$home\n", decodedText(remotePwd.stdout))
            val work = Files.createDirectory(home.resolve("work"))
            val script = """cat; printf '%s' "${'$'}TAG:${'$'}1" >&2; printf done > marker; exit 7"""
            val ran =
                MachineExecRpc.exec(
                    local,
                    argv = args("/bin/sh", "-c", script, "exec", "a b; literal"),
                    cwd = present("work"),
                    env = Optional.Value(mapOf("TAG" to "café")),
                    input = present("AAH/"),
                    on = present(ALIAS),
                    timeout = present(600.0),
                )
            assertContentEquals(byteArrayOf(0, 1, -1), Base64.getDecoder().decode(ran.stdout))
            assertEquals("café:a b; literal", decodedText(ran.stderr))
            assertEquals(present(7), ran.code)
            assertEquals(OptionalNullable.Null, ran.signal)
            assertFalse(ran.truncated)
            assertFalse(ran.timedOut)
            assertEquals("done", Files.readString(work.resolve("marker")))
            assertTrue(Files.notExists(pair.core.scratch.resolve("marker")))
            val literal = MachineExecRpc.exec(local, argv = args("printf", "%s", "\$HOME; *"))
            assertEquals("\$HOME; *", decodedText(literal.stdout))
            for (input in listOf(OptionalNullable.Omitted, OptionalNullable.Null)) {
                val stdinClosed = MachineExecRpc.exec(local, line = present("wc -c"), input = input)
                assertEquals("0", decodedText(stdinClosed.stdout).trim())
            }
            val signalled = MachineExecRpc.exec(local, line = present("kill -TERM \$\$"))
            assertEquals(OptionalNullable.Null, signalled.code)
            assertEquals(present(15), signalled.signal)
            assertFalse(signalled.timedOut)
            val timed = MachineExecRpc.exec(local, line = present("exec sleep 60"), timeout = present(0.25))
            assertTrue(timed.timedOut)
            assertEquals(OptionalNullable.Null, timed.code)
            assertTrue(timed.ms > 0u)

            rejectBadExecs(local, work)
            assertTrue(TerminalListRpc.list(local, all = Optional.Value(true)).terminals.isEmpty())
            Files.writeString(pair.offline, "generation")
            pair.core.restart { restarted ->
                assertRpcError("needs_update") {
                    MachineExecRpc.exec(restarted, line = present("printf x"), on = present(ALIAS))
                }
                assertEquals(
                    "needs_update",
                    MachineListRpc
                        .list(restarted)
                        .machines
                        .single()
                        .state,
                )
            }
        }

    @Test
    fun machineExecEndsProgramsOnExitTimeoutAndDisconnect() =
        withPair { pair, local, _ ->
            pair.addVia(local)
            val childPid = """sleep 60 & child=${'$'}!; kill -0 "${'$'}child" || exit 9; printf '%s' "${'$'}child";"""
            val exited = MachineExecRpc.exec(local, line = present("$childPid exit 3"))
            assertEquals(present(3), exited.code)
            awaitCondition { !processRunning(decodedText(exited.stdout).toLong()) }

            val timed = MachineExecRpc.exec(local, line = present("$childPid wait"), timeout = present(0.5))
            assertTrue(timed.timedOut)
            awaitCondition { !processRunning(decodedText(timed.stdout).toLong()) }

            val pidFile = pair.peer.scratch.resolve("running-pid")
            val remoteScript = """sleep 60 & printf '%s' "${'$'}!" > '$pidFile'; wait"""
            coroutineScope {
                val pending =
                    async {
                        runCatching { MachineExecRpc.exec(local, line = present(remoteScript), on = present(ALIAS)) }
                    }
                awaitCondition { Files.exists(pidFile) && Files.size(pidFile) > 0 }
                val pid = Files.readString(pidFile).toLong()
                assertTrue(processRunning(pid))
                local.close()
                assertIs<RpcOutcomeUnknownException>(pending.await().exceptionOrNull())
                awaitCondition { !processRunning(pid) }
            }
        }

    @Test
    fun machineExecEnforcesInputAndOutputLimits() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(30_000) {
                    core.withSession { session ->
                        val max = 8 * MIB
                        val input = Base64.getEncoder().encodeToString(ByteArray(max + 1))
                        val accepted = Base64.getEncoder().encodeToString(ByteArray(max))
                        val counted = MachineExecRpc.exec(session, line = present("wc -c"), input = present(accepted))
                        assertEquals(max.toString(), decodedText(counted.stdout).trim())
                        assertInvalidParams {
                            MachineExecRpc.exec(session, argv = args("true"), input = present(input))
                        }

                        val line = "head -c ${max + 1} /dev/zero; head -c ${MIB + 1} /dev/zero >&2; exit 6"
                        val output = MachineExecRpc.exec(session, line = present(line))
                        assertTrue(output.truncated)
                        assertContentEquals(ByteArray(max), Base64.getDecoder().decode(output.stdout))
                        assertContentEquals(ByteArray(MIB), Base64.getDecoder().decode(output.stderr))
                        assertEquals(present(6), output.code)
                        assertFalse(output.timedOut)
                    }
                }
            }
        }

    @Test
    fun serverStatusTracksCoreAndHolderCounts() =
        withPair { _, local, remote ->
            val empty = ServerStatusRpc.status(local)
            val hello = HelloRpc.result(local)
            val peer = ServerStatusRpc.status(remote)
            assertEquals(hello.core, empty.core)
            assertEquals("0.1.23", empty.version)
            assertNotEquals(peer.core.id, empty.core.id)
            assertNotEquals(peer.pid, empty.pid)
            val parent = MachineExecRpc.exec(local, argv = args("/bin/sh", "-c", "printf '%s' \"\$PPID\""))
            assertEquals(decodedText(parent.stdout).toUInt(), empty.pid)
            assertEquals(0uL, empty.live)
            assertEquals(0uL, empty.finished)
            assertEquals(hello.keepsRunningAfterLogout, empty.keepsRunningAfterLogout)
            assertEquals(hello.logoutLingerUser, empty.logoutLingerUser)
            assertEquals(OptionalNullable.Null, empty.installedBy)
            val address = TerminalRunRpc.run(local, argv = args("sleep", "60")).address
            val live = ServerStatusRpc.status(local)
            assertEquals(empty.pid, live.pid)
            awaitCondition { ServerStatusRpc.status(local).uptimeMs > empty.uptimeMs }
            assertEquals(1uL, live.live)
            assertEquals(0uL, live.finished)
            val holder = assertIs<OptionalNullable.Value<*>>(live.holder).value
            val current = live.holders.single { it.current }
            assertEquals(current, holder)
            assertTrue(current.pid > 0u)
            assertTrue(current.instance.isNotEmpty())
            assertEquals(1uL, current.terminals)
            assertEquals("finished", TerminalKillRpc.kill(local, address).state)
            val finished = ServerStatusRpc.status(local)
            assertEquals(0uL, finished.live)
            assertEquals(1uL, finished.finished)
            assertEquals(current.copy(terminals = 0u), finished.holders.single { it.current })
            assertEquals(0uL, ServerStatusRpc.status(remote).live)
        }

    private suspend fun rejectBadExecs(
        session: HerdrSession,
        work: Path,
    ) {
        assertRpcError("machine_unknown") {
            MachineExecRpc.exec(session, line = present("printf x"), on = present("missing"))
        }
        assertInvalidParams { MachineExecRpc.exec(session) }
        assertInvalidParams { MachineExecRpc.exec(session, argv = args("true"), line = present("true")) }
        for (seconds in listOf(0.0, -0.25, 600.001)) {
            assertInvalidParams { MachineExecRpc.exec(session, argv = args("true"), timeout = present(seconds)) }
        }
        assertInvalidParams { MachineExecRpc.exec(session, argv = args("true"), input = present("!")) }
        assertRpcError("spawn_failed") { MachineExecRpc.exec(session, argv = args(work.toString())) }
        assertRpcError("spawn_failed") {
            MachineExecRpc.exec(session, argv = args("true"), cwd = present("work/marker"), on = present(ALIAS))
        }
    }

    private fun withPair(block: suspend (PairFixture, HerdrSession, HerdrSession) -> Unit) =
        PinnedCoreFixture.start().use { peer ->
            runBlocking {
                withTimeout(45_000) {
                    peer.withSession { remote ->
                        val route = makeRoute(peer)
                        val ssh = peer.scratch.resolve("fixture-ssh")
                        executable(
                            ssh,
                            """#!/bin/sh
                            |[ "${'$'}1" = 'ssh://fixture@127.0.0.1:2222' ] || exit 255
                            |exec '$route' "${'$'}2" default
                            |
                            """.trimMargin(),
                        )
                        PinnedCoreFixture.start(mapOf("HC_SSH" to ssh.toString())).use { core ->
                            core.withSession { local -> block(PairFixture(core, peer, route), local, remote) }
                        }
                    }
                }
            }
        }

    private fun makeRoute(peer: PinnedCoreFixture): Path {
        val config = peer.transportConfig()
        val bin = Files.createDirectory(peer.scratch.resolve("bin"))
        Files.createSymbolicLink(bin.resolve("herdr-core"), Path.of(config.executable))
        val session = config.environment.getValue("HC_SESSION")
        val wrongGeneration = """{"jsonrpc":"2.0","id":1,"method":"hello","params":{"generation":2}}"""
        val isolation =
            listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME")
                .joinToString(" ") { "$it='${config.environment.getValue(it)}'" }
        val route = peer.scratch.resolve("route")
        val path = "$bin:${config.environment.getValue("PATH")}"
        executable(
            route,
            """#!/bin/sh
            |case "${'$'}{2-}:${'$'}1" in
            |    default:*|*"HC_SESSION=$session "*) ;;
            |    *) exit 255 ;;
            |esac
            |run_peer() { exec env -i $isolation HC_SESSION='$session' PATH='$path' /bin/sh -c "${'$'}1"; }
            |mode='${peer.scratch.resolve("offline")}'
            |if [ ! -f "${'$'}mode" ]; then run_peer "${'$'}1"; fi
            |case "${'$'}(cat "${'$'}mode")" in
            |    generation)
            |        IFS= read -r ignored || exit 255
            |        printf '%s\n' '$wrongGeneration' | run_peer "${'$'}1"
            |        exit ${'$'}?
            |        ;;
            |    login) echo 'Permission denied (publickey)' >&2 ;;
            |    *) echo 'fixture peer offline' >&2 ;;
            |esac
            |exit 255
            |
            """.trimMargin(),
        )
        return route
    }

    private class PairFixture(
        val core: PinnedCoreFixture,
        val peer: PinnedCoreFixture,
        val route: Path,
    ) {
        val peerSession: String = peer.transportConfig().environment.getValue("HC_SESSION")
        val offline: Path = peer.scratch.resolve("offline")

        suspend fun addVia(session: HerdrSession): Machine =
            MachineAddRpc.add(
                session,
                name = present(ALIAS),
                sessionName = present(peerSession),
                temporary = Optional.Value(true),
                via = present(route.toString()),
            )

        suspend fun rejectBadAdds(session: HerdrSession) {
            assertRpcError("invalid_params", -32602) { MachineAddRpc.add(session) }
            assertRpcError("invalid_params", -32602) {
                MachineAddRpc.add(session, target = present("127.0.0.1"), via = present(route.toString()))
            }
            assertRpcError("invalid_params", -32602) { MachineAddRpc.add(session, target = present("-bad")) }
            assertRpcError("invalid_params", -32602) { MachineAddRpc.add(session, via = present(route.toString())) }
            assertRpcError("invalid_params", -32602) {
                MachineAddRpc.add(session, name = present(ALIAS), via = present("$route\n"))
            }
            assertRpcError("invalid_params", -32602) {
                MachineAddRpc.add(
                    session,
                    name = present(ALIAS),
                    sessionName = present("bad name"),
                    via = present(route.toString()),
                )
            }
            assertRpcError("hc_missing") {
                MachineAddRpc.add(session, name = present(ALIAS), via = present("$route-missing"))
            }
            try {
                Files.writeString(offline, "offline")
                assertRpcError("unreachable") { addVia(session) }
                Files.writeString(offline, "login")
                assertRpcError("needs_login") { addVia(session) }
                Files.writeString(offline, "generation")
                assertRpcError("incompatible") { addVia(session) }
            } finally {
                Files.deleteIfExists(offline)
            }
            assertTrue(MachineListRpc.list(session).machines.isEmpty())
        }
    }

    private companion object {
        const val ALIAS = "machine-peer"
        const val MIB = 1024 * 1024

        fun <T> present(value: T) = OptionalNullable.Value(value)

        fun args(vararg values: String) = Optional.Value(values.toList())

        fun decodedText(base64: String) = Base64.getDecoder().decode(base64).decodeToString()

        fun processRunning(pid: Long) = Files.exists(Path.of("/proc/$pid/exe"))

        fun executable(
            path: Path,
            source: String,
        ) {
            Files.writeString(path, source)
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"))
        }

        suspend fun addresses(session: HerdrSession) = TerminalListRpc.list(session).terminals.map { it.address }

        suspend fun awaitCondition(condition: suspend () -> Boolean) =
            withTimeout(10_000) {
                while (!condition()) delay(25)
            }

        suspend fun assertRpcError(
            kind: String,
            code: Int = -32000,
            call: suspend () -> Unit,
        ) {
            val error = assertFailsWith<RpcException> { call() }
            assertEquals(code, error.code)
            assertEquals(JsonPrimitive(kind), assertNotNull(error.data).jsonObject["kind"])
        }

        suspend fun assertInvalidParams(call: suspend () -> Unit) = assertRpcError("invalid_params", -32602, call)

        fun assertProfile(
            expected: Machine,
            actual: MachineView,
        ) {
            assertEquals(expected.name, actual.name)
            assertEquals(expected.id, actual.id)
            assertEquals(expected.host, actual.host)
            assertEquals(expected.version, actual.version)
            assertEquals(expected.target, actual.target)
            assertEquals(expected.via, actual.via)
            assertEquals(expected.temporary, actual.temporary)
            assertEquals(expected.session, actual.session)
            assertEquals(expected.keepsRunningAfterLogout, actual.keepsRunningAfterLogout)
            assertEquals(expected.logoutLingerUser, actual.logoutLingerUser)
        }

        fun PinnedCoreFixture.startDaemon() {
            connect().use { assertNotNull(it.callJson(1, "hello", """{"generation":1}""")["result"]) }
        }

        suspend fun PinnedCoreFixture.restart(block: suspend (HerdrSession) -> Unit) {
            stopServer()
            startDaemon()
            withSession(block)
        }

        suspend fun PinnedCoreFixture.withSession(block: suspend (HerdrSession) -> Unit) {
            val config = transportConfig()
            val isolated =
                LocalProcessConfig(config.executable, config.arguments, config.environment, workingDirectory = scratch)
            val transport = LocalProcessTransport.start(isolated)
            val limits = SessionLimits(jsonLine = JsonLineLimits(maxLineBytes = 13 * MIB))
            val session = HerdrSession.connect(transport, limits = limits)
            try {
                block(session)
            } finally {
                session.close()
            }
        }
    }
}
