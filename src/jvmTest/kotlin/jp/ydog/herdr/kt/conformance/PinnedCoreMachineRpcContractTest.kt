package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.protocol.JsonLineLimits
import jp.ydog.herdr.kt.rpc.generated.DocGetResult
import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.DocSetResult
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.Machine
import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.MachineListRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRenameRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRmRpc
import jp.ydog.herdr.kt.rpc.generated.MachineView
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.SessionLimits
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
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
                MachineAddRpc.add(local, name = present(added.name), via = present(shellQuote(pair.route.toString())))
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
                        target = shellQuote(pair.route.toString()),
                        session = present(pair.peerSession),
                        temporary = Optional.Value(true),
                        via = Optional.Value(true),
                    ),
                    via,
                )
            }
        }

    @Test
    fun machineListShowsProfilesAndLineState() =
        withPair { pair, local, remote ->
            assertEquals(emptyList(), MachineListRpc.list(local).machines)
            val added = pair.addVia(local)
            assertEquals(present(pair.peerSession), added.session)
            assertEquals(Optional.Value(true), added.via)
            assertEquals(Optional.Value(true), added.temporary)
            assertEquals(shellQuote(pair.route.toString()), added.target)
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
            assertRpcError("unavailable") { DocGetRpc.get(local, "notes", present(added.name)) }
            assertRpcError("unavailable") { DocSetRpc.set(local, "notes", JsonNull, 0u, present(added.name)) }
            assertEquals(ALIAS, MachineRmRpc.rm(local, ALIAS).removed)
            assertEquals(emptyList(), MachineListRpc.list(local).machines)
        }

    @Test
    fun documentReadReportsUnavailableAndIncompatibleMachineThenRecovers() =
        withPair { pair, local, remote ->
            val machine = pair.addVia(local)
            val on = present(machine.name)
            val value = JsonPrimitive("saved on peer")
            DocSetRpc.set(remote, "notes", value, 0u)
            MachineConnectRpc.connect(local, machine.name)
            assertEquals(DocGetResult(value, 1u), DocGetRpc.get(local, "notes", present(machine.id)))
            assertRpcError("invalid_params", -32602) { DocGetRpc.get(local, "bad/name", on) }

            Files.writeString(pair.offline, "offline")
            pair.peer.stopServer()
            awaitMachineState(local, "unreachable")
            assertRpcError("unavailable") { DocGetRpc.get(local, "notes", on) }
            assertRpcError("unavailable") { DocSetRpc.set(local, "notes", JsonNull, 1u, on) }

            val replacement = JsonPrimitive("edited while disconnected")
            pair.peer.startDaemon()
            pair.peer.withSession {
                assertEquals(DocGetResult(value, 1u), DocGetRpc.get(it, "notes"))
                assertEquals(DocSetResult(2u), DocSetRpc.set(it, "notes", replacement, 1u))
            }
            Files.writeString(pair.offline, "generation")
            awaitMachineState(local, "needs_update")
            assertRpcError("needs_update") { DocGetRpc.get(local, "notes", on) }
            assertRpcError("needs_update") { DocSetRpc.set(local, "notes", JsonNull, 2u, on) }

            Files.delete(pair.offline)
            awaitMachineState(local, "connected")
            assertEquals(DocGetResult(replacement, 2u), DocGetRpc.get(local, "notes", on))
            assertEquals(DocGetResult(JsonNull, 0u), DocGetRpc.get(local, "notes"))
        }

    @Test
    fun documentWritePreservesPeerConflictAndWinningValue() =
        withPair { pair, local, remote ->
            val machine = pair.addVia(local)
            MachineConnectRpc.connect(local, machine.name)
            val on = present(machine.name)
            val initial = JsonPrimitive("initial")
            val winner = JsonPrimitive("competing peer update")
            assertEquals(DocSetResult(1u), DocSetRpc.set(local, "notes", initial, 0u, on))
            val stale = DocGetRpc.get(local, "notes", on)
            assertEquals(DocGetResult(initial, 1u), stale)
            assertEquals(DocSetResult(2u), DocSetRpc.set(remote, "notes", winner, stale.version))

            val conflict = assertRpcError("conflict") { DocSetRpc.set(local, "notes", JsonNull, stale.version, on) }
            assertEquals("document \"notes\" is at version 2, not 1", conflict.message)
            val hint = conflict.data?.jsonObject?.get("hint")
            assertEquals(JsonPrimitive("read doc.get and retry with its version"), hint)
            assertRpcError("invalid_params", -32602) { DocSetRpc.set(local, "bad/name", winner, 0u, on) }
            assertEquals(DocGetResult(winner, 2u), DocGetRpc.get(remote, "notes"))
            val current = DocGetRpc.get(local, "notes", on)
            assertEquals(DocGetResult(winner, 2u), current)
            assertEquals(DocSetResult(3u), DocSetRpc.set(local, "notes", JsonNull, current.version, on))
            assertEquals(DocGetResult(JsonNull, 3u), DocGetRpc.get(remote, "notes"))
            assertEquals(DocGetResult(JsonNull, 0u), DocGetRpc.get(local, "notes"))
        }

    @Test
    fun documentWritePreservesPeerSaveErrorAndRollback() =
        withPair { pair, local, remote ->
            val machine = pair.addVia(local)
            assertEquals("connected", MachineConnectRpc.connect(local, machine.name).state)
            val on = present(machine.name)
            val original = JsonPrimitive("peer value")
            val replacement = JsonPrimitive("replacement")
            assertEquals(DocSetResult(1u), DocSetRpc.set(local, "notes", original, 0u, on))

            val docs = pair.peer.documentStore
            val persisted = Files.readAllBytes(docs)
            val obstacle = Files.createDirectory(docs.resolveSibling("docs.tmp"))
            try {
                val direct = assertRpcError("internal", -32603) { DocSetRpc.set(remote, "notes", replacement, 1u) }
                val routed = assertRpcError("internal", -32603) { DocSetRpc.set(local, "notes", replacement, 1u, on) }
                assertTrue(direct.message.startsWith("cannot save document: "), direct.message)
                assertEquals(JsonPrimitive(""), direct.data?.jsonObject?.get("hint"))
                assertEquals(direct.message, routed.message)
                assertEquals(direct.data, routed.data)
                assertEquals(DocGetResult(original, 1u), DocGetRpc.get(local, "notes", on))
                assertEquals(DocGetResult(JsonNull, 0u), DocGetRpc.get(local, "notes"))
                assertContentEquals(persisted, Files.readAllBytes(docs))
            } finally {
                Files.delete(obstacle)
            }

            assertEquals(DocSetResult(2u), DocSetRpc.set(local, "notes", replacement, 1u, on))
            assertEquals(DocGetResult(replacement, 2u), DocGetRpc.get(remote, "notes"))
            assertEquals(DocGetResult(JsonNull, 0u), DocGetRpc.get(local, "notes"))
        }

    @Test
    fun documentReadRejectsRegisteredDisconnectedReversePeer() =
        withPair { pair, local, remote ->
            val incoming = HelloRpc.result(local).core.id
            val machine = pair.addVia(local)
            assertEquals("connected", MachineConnectRpc.connect(local, machine.name).state)
            pair.core.stopServer()

            assertTrue(MachineListRpc.list(remote).machines.isEmpty())
            awaitCondition {
                val failure = assertFailsWith<RpcException> { TerminalGetRpc.get(remote, "$incoming/t1") }
                failure.code == -32000 && failure.message.endsWith(" is not connected")
            }
            assertRpcError("machine_unknown") { DocGetRpc.get(remote, "notes", present(incoming)) }
            assertRpcError("machine_unknown") { DocSetRpc.set(remote, "notes", JsonNull, 0u, present(incoming)) }
        }

    @Test
    fun documentReadReportsNeedsUpdateWhenConnectedMachineLacksMethod() =
        PinnedCoreFixture.start().use { core ->
            val route = core.scratch.resolve("doc-missing-peer.py")
            checkNotNull(javaClass.getResourceAsStream("/doc-missing-peer.py")).use { Files.copy(it, route) }
            runBlocking {
                withTimeout(20_000) {
                    core.withSession { local ->
                        val path = shellQuote(core.transportConfig().environment.getValue("PATH"))
                        val machine =
                            MachineAddRpc.add(
                                local,
                                name = present(ALIAS),
                                temporary = Optional.Value(true),
                                via = present("env -i PATH=$path python3 -I ${shellQuote(route.toString())}"),
                            )
                        assertEquals("connected", MachineConnectRpc.connect(local, machine.name).state)
                        val on = present(machine.name)
                        val read = assertRpcError("needs_update") { DocGetRpc.get(local, "notes", on) }
                        val write = assertRpcError("needs_update") { DocSetRpc.set(local, "notes", JsonNull, 0u, on) }
                        assertEquals("$ALIAS's hc is older and has no doc.get", read.message)
                        assertEquals("$ALIAS's hc is older and has no doc.set", write.message)
                        val update = JsonPrimitive("hc machine update $ALIAS")
                        assertEquals(update, read.data?.jsonObject?.get("hint"))
                        assertEquals(update, write.data?.jsonObject?.get("hint"))
                        val connected = MachineListRpc.list(local).machines.single()
                        assertEquals("connected", connected.state)
                    }
                }
            }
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
                            |exec ${shellQuote(route.toString())} "${'$'}2" default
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
                .joinToString(" ") { "$it=${shellQuote(config.environment.getValue(it))}" }
        val route = peer.scratch.resolve("route")
        val path = "$bin:${config.environment.getValue("PATH")}"
        executable(
            route,
            """#!/bin/sh
            |case "${'$'}{2-}:${'$'}1" in
            |    default:*|*"HC_SESSION=$session "*) ;;
            |    *) exit 255 ;;
            |esac
            |run_peer() { exec env -i $isolation HC_SESSION=${shellQuote(session)} PATH=${shellQuote(path)} /bin/sh -c "${'$'}1"; }
            |mode=${shellQuote(peer.scratch.resolve("offline").toString())}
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
                via = present(shellQuote(route.toString())),
            )

        suspend fun rejectBadAdds(session: HerdrSession) {
            assertRpcError("invalid_params", -32602) { MachineAddRpc.add(session) }
            assertRpcError("invalid_params", -32602) {
                MachineAddRpc.add(session, target = present("127.0.0.1"), via = present(shellQuote(route.toString())))
            }
            assertRpcError("invalid_params", -32602) { MachineAddRpc.add(session, target = present("-bad")) }
            assertRpcError("invalid_params", -32602) {
                MachineAddRpc.add(session, via = present(shellQuote(route.toString())))
            }
            assertRpcError("invalid_params", -32602) {
                MachineAddRpc.add(session, name = present(ALIAS), via = present("$route\n"))
            }
            assertRpcError("invalid_params", -32602) {
                MachineAddRpc.add(
                    session,
                    name = present(ALIAS),
                    sessionName = present("bad name"),
                    via = present(shellQuote(route.toString())),
                )
            }
            assertRpcError("hc_missing") {
                MachineAddRpc.add(session, name = present(ALIAS), via = present(shellQuote("$route-missing")))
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

        suspend fun awaitMachineState(
            session: HerdrSession,
            state: String,
        ) = awaitCondition {
            val machines = MachineListRpc.list(session).machines
            machines.single().state == state
        }

        suspend fun assertRpcError(
            kind: String,
            code: Int = -32000,
            call: suspend () -> Unit,
        ): RpcException {
            val error = assertFailsWith<RpcException> { call() }
            assertEquals(code, error.code)
            assertEquals(JsonPrimitive(kind), assertNotNull(error.data).jsonObject["kind"])
            return error
        }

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
