package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineListRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRenameRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRmRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PinnedCoreOfficialMachinesProofTest {
    private fun executable(
        path: Path,
        body: String,
    ): Path {
        Files.writeString(path, "#!/bin/sh\n$body\n")
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"))
        return path
    }

    private fun sshRoutes(routes: String): String =
        """case "${'$'}1" in
          |$routes
          |*) exit 255 ;;
          |esac
        """.trimMargin()

    private fun peerCommand(peer: PinnedCoreFixture): String {
        val config = peer.transportConfig()
        val exports =
            listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
                .joinToString(" ") { "$it='${config.environment.getValue(it)}'" }
        return "exec env $exports '${config.executable}' connect"
    }

    private suspend fun <T> withSession(
        core: PinnedCoreFixture,
        body: suspend (HerdrSession) -> T,
    ): T {
        val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
        try {
            return body(session)
        } finally {
            session.close()
        }
    }

    private fun kind(error: RpcException): String =
        error.data!!
            .jsonObject
            .getValue("kind")
            .jsonPrimitive.content

    @Test
    fun longNamesAreAllocatedAndExplicitCollisionsRejected() {
        PinnedCoreFixture.start().use { first ->
            PinnedCoreFixture.start().use { second ->
                PinnedCoreFixture.start().use { third ->
                    val peers = listOf(first, second, third)
                    peers.forEach { it.connect() }
                    val hosts = (7..9).map { "alice@build-runner-staging-eu-west-3-node-0$it.example.com" }
                    val routes =
                        hosts.zip(peers).joinToString("\n") { (host, peer) ->
                            "'$host') ${peerCommand(peer)} ;;"
                        }
                    val ssh = executable(first.scratch.resolve("ssh"), sshRoutes(routes))
                    PinnedCoreFixture.start(mapOf("HC_SSH" to ssh.toString())).use { desk ->
                        runBlocking {
                            withTimeout(30_000) {
                                withSession(desk) { session ->
                                    val expected =
                                        listOf(
                                            "build-runner-staging-eu-west-3-n",
                                            "build-runner-staging-eu-west-3-2",
                                            "build-runner-staging-eu-west-3-3",
                                        )
                                    hosts.forEachIndexed { index, host ->
                                        val added =
                                            MachineAddRpc.add(
                                                session,
                                                target = OptionalNullable.Value(host),
                                                sessionName = OptionalNullable.Value("test"),
                                            )
                                        assertEquals(expected[index], added.name)
                                        assertEquals(host, added.target)
                                        assertEquals(OptionalNullable.Value("test"), added.session)
                                    }
                                    assertEquals(
                                        expected.toSet(),
                                        MachineListRpc
                                            .list(session)
                                            .machines
                                            .map { it.name }
                                            .toSet(),
                                    )
                                    val error =
                                        assertFailsWith<RpcException> {
                                            MachineAddRpc
                                                .add(
                                                    session,
                                                    target = OptionalNullable.Value("other"),
                                                    name = OptionalNullable.Value(expected.first()),
                                                )
                                        }
                                    assertEquals("name_taken", kind(error))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun releaseGates(
        root: Path,
        hosts: List<String>,
    ) {
        while (!hosts.all { Files.exists(root.resolve(it)) }) delay(10)
        withContext(Dispatchers.IO) {
            hosts.forEach { host ->
                val writer = ProcessBuilder("timeout", "5", "sh", "-c", "printf 'go\\n' > '$root/gate-$host'").start()
                check(writer.waitFor() == 0)
            }
        }
    }

    @Test
    fun concurrentAddsAllocateDifferentNames() {
        PinnedCoreFixture.start().use { first ->
            PinnedCoreFixture.start().use { second ->
                first.connect()
                second.connect()
                val hosts = listOf("build-runner-staging-eu-west-3-node-07", "build-runner-staging-eu-west-3-node-08")
                hosts.forEach { host ->
                    val process = ProcessBuilder("mkfifo", first.scratch.resolve("gate-$host").toString()).start()
                    check(process.waitFor() == 0)
                }
                val routes =
                    hosts.zip(listOf(first, second)).joinToString("\n") { (host, peer) ->
                        """'$host')
                          |touch '${first.scratch}/$host'
                          |read token < '${first.scratch}/gate-$host'
                          |${peerCommand(peer)} ;;
                        """.trimMargin()
                    }
                val ssh = executable(first.scratch.resolve("ssh"), sshRoutes(routes))
                PinnedCoreFixture.start(mapOf("HC_SSH" to ssh.toString())).use { desk ->
                    runBlocking {
                        withTimeout(30_000) {
                            withSession(desk) { session ->
                                withSession(desk) { other ->
                                    coroutineScope {
                                        val adds =
                                            hosts.zip(listOf(session, other)).map { (host, client) ->
                                                async {
                                                    MachineAddRpc.add(client, target = OptionalNullable.Value(host))
                                                }
                                            }
                                        releaseGates(first.scratch, hosts)
                                        val names = adds.map { it.await().name }.toSet()
                                        assertEquals(
                                            setOf(
                                                "build-runner-staging-eu-west-3-n",
                                                "build-runner-staging-eu-west-3-2",
                                            ),
                                            names,
                                        )
                                        assertEquals(
                                            names,
                                            MachineListRpc
                                                .list(session)
                                                .machines
                                                .map { it.name }
                                                .toSet(),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun hostNamingNormalizationAndInvalidTargets() {
        PinnedCoreFixture.start().use { peer ->
            peer.connect()
            val ssh = executable(peer.scratch.resolve("ssh"), peerCommand(peer))
            PinnedCoreFixture.start(mapOf("HC_SSH" to ssh.toString())).use { desk ->
                runBlocking {
                    withTimeout(30_000) {
                        withSession(desk) { session ->
                            val cases =
                                listOf(
                                    Triple("rohan", "rohan", "rohan"),
                                    Triple("can@Rohan.lan", "rohan", "can@Rohan.lan"),
                                    Triple("ssh://can@rohan:2222", "rohan", "ssh://can@rohan:2222"),
                                    Triple("rohan:2222", "rohan", "ssh://rohan:2222"),
                                    Triple("t14", "t14-2", "t14"),
                                    Triple("t440s", "t440s-2", "t440s"),
                                )
                            cases.forEach { (target, name, normalized) ->
                                val result = MachineAddRpc.add(session, target = OptionalNullable.Value(target))
                                assertEquals(name, result.name)
                                assertEquals(normalized, result.target)
                                MachineRmRpc.rm(session, name)
                            }
                            listOf("-oProxyCommand=x", "a b", "t14!").forEach { target ->
                                val error =
                                    assertFailsWith<RpcException> {
                                        MachineAddRpc.add(session, target = OptionalNullable.Value(target))
                                    }
                                assertEquals("invalid_params", kind(error), target)
                            }
                            assertTrue(MachineListRpc.list(session).machines.isEmpty())
                        }
                    }
                }
            }
        }
    }

    @Test
    fun twoSessionsOnOneBoxHaveDistinctMachineIds() {
        PinnedCoreFixture.start().use { first ->
            val shared =
                first.transportConfig().environment.filterKeys {
                    it in setOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME")
                }
            val secondSession = "scratch-${ProcessHandle.current().pid()}"
            PinnedCoreFixture.start(shared + ("HC_SESSION" to secondSession)).use { second ->
                first.connect()
                second.connect()
                val ssh =
                    executable(
                        first.scratch.resolve("ssh"),
                        sshRoutes("rohan) ${peerCommand(first)} ;;\nscratch) ${peerCommand(second)} ;;"),
                    )
                PinnedCoreFixture.start(mapOf("HC_SSH" to ssh.toString())).use { desk ->
                    runBlocking {
                        withTimeout(30_000) {
                            withSession(desk) { session ->
                                val one = MachineAddRpc.add(session, target = OptionalNullable.Value("rohan"))
                                val two =
                                    MachineAddRpc.add(
                                        session,
                                        target = OptionalNullable.Value("scratch"),
                                        name = OptionalNullable.Value("rohan-scratch"),
                                        sessionName = OptionalNullable.Value(secondSession),
                                    )
                                assertNotEquals(one.id, two.id)
                                assertEquals(OptionalNullable.Value(secondSession), two.session)
                                assertEquals(
                                    setOf(one.id, two.id),
                                    MachineListRpc
                                        .list(session)
                                        .machines
                                        .map { it.id }
                                        .toSet(),
                                )
                                MachineRmRpc.rm(session, "rohan-scratch")
                            }
                        }
                    }
                }
            }
        }
    }

    private fun probeScenarios(native: String): List<Pair<String, String>> =
        listOf(
            """case "${'$'}2" in sh\ *) exit 0 ;; esac
                        |$native
            """.trimMargin() to "success",
            """case "${'$'}2" in
                        |sh\ *) echo 'is: -c: line 2: syntax error: unexpected end of file' >&2; exit 2 ;;
                        |esac
                        |$native
            """.trimMargin() to "success",
            """case "${'$'}2" in
                        |sh\ *) echo "Der Befehl 'sh' konnte nicht gefunden werden." >&2; exit 127 ;;
                        |esac
                        |$native
            """.trimMargin() to "success",
            """case "${'$'}2" in
                        |sh\ *) echo "'sh' 不是內部或外部命令、可執行的程式或批次檔。" >&2; exit 127 ;;
                        |esac
                        |$native
            """.trimMargin() to "success",
            """case "${'$'}2" in
                        |sh\ *) echo "sh : 無法辨識 'sh' 詞彙是否為 Cmdlet、函數、指令檔或可執行程式的名稱。" >&2; exit 1 ;;
                        |esac
                        |$native
            """.trimMargin() to "success",
            "echo 'herdr-core is not installed here' >&2; exit 127" to "hc_missing",
            "echo 'Connection timed out' >&2; exit 255" to "unreachable",
            """case "${'$'}2" in sh\ *) exit 0 ;; esac
                        |printf '%s\n' '{"jsonrpc":"2.0","id":1,"error":{"data":{"kind":"unsupported_generation"}}}'
            """.trimMargin() to "incompatible",
            """case "${'$'}2" in sh\ *) exit 0 ;; esac
                        |printf '%s\n' '{"jsonrpc":"2.0","id":1,"error":{"message":"native startup failed","data":{"kind":"unavailable"}}}'
            """.trimMargin() to "unavailable",
            """case "${'$'}2" in sh\ *) exit 0 ;; esac
                        |echo 'Windows retry error' >&2; exit 1
            """.trimMargin() to "unreachable",
        )

    @Test
    fun probeFallbackAndErrorsReachTypedRpc() {
        PinnedCoreFixture.start().use { peer ->
            peer.connect()
            val scenarios = probeScenarios(peerCommand(peer))
            runBlocking {
                withTimeout(60_000) {
                    withSession(peer) { remote ->
                        val peerId = ServerStatusRpc.status(remote).core.id
                        scenarios.forEachIndexed { index, (script, expected) ->
                            val ssh = executable(peer.scratch.resolve("ssh-$index"), script)
                            PinnedCoreFixture.start(mapOf("HC_SSH" to ssh.toString())).use { desk ->
                                withSession(desk) { local ->
                                    if (expected == "success") {
                                        val result =
                                            MachineAddRpc.add(local, target = OptionalNullable.Value("windows"))
                                        assertEquals(peerId, result.id)
                                    } else {
                                        val error =
                                            assertFailsWith<RpcException> {
                                                MachineAddRpc.add(local, target = OptionalNullable.Value("windows"))
                                            }
                                        assertEquals(expected, kind(error), "probe scenario $index")
                                        if (expected == "unavailable") {
                                            assertEquals("native startup failed", error.message)
                                        }
                                        if (index == scenarios.lastIndex) {
                                            assertTrue(error.message.orEmpty().endsWith("the connection closed"))
                                        }
                                        assertTrue(MachineListRpc.list(local).machines.isEmpty())
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun peerVersionBannerAndFailedAddAreVisible() {
        PinnedCoreFixture.start().use { peer ->
            peer.connect()
            val ssh =
                executable(
                    peer.scratch.resolve("ssh"),
                    """case "${'$'}1" in
                      |noisy-rohan) echo 'Welcome to rohan!'; ${peerCommand(peer)} ;;
                      |*) echo 'Connection timed out' >&2; exit 255 ;;
                      |esac
                    """.trimMargin(),
                )
            PinnedCoreFixture.start(mapOf("HC_SSH" to ssh.toString())).use { desk ->
                runBlocking {
                    withTimeout(30_000) {
                        withSession(peer) { remote ->
                            withSession(desk) { local ->
                                val peerStatus = ServerStatusRpc.status(remote)
                                val added = MachineAddRpc.add(local, target = OptionalNullable.Value("noisy-rohan"))
                                assertEquals(peerStatus.core.id, added.id)
                                val before = MachineListRpc.list(local).machines
                                assertEquals(peerStatus.version, before.single().version)
                                val error =
                                    assertFailsWith<RpcException> {
                                        MachineAddRpc.add(local, target = OptionalNullable.Value("offline"))
                                    }
                                assertEquals("unreachable", kind(error))
                                assertEquals(before.map { it.id }, MachineListRpc.list(local).machines.map { it.id })
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun addedRenamedAndForgottenViaIsolatedPeer() {
        PinnedCoreFixture.start().use { peer ->
            PinnedCoreFixture.start().use { desk ->
                val config = peer.transportConfig()
                val bridge = desk.scratch.resolve("peer")
                val exports =
                    listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
                        .joinToString("\n") { "export $it='${config.environment.getValue(it)}'" }
                Files.writeString(
                    bridge,
                    """#!/bin/sh
$exports
exec '${config.executable}' connect
""",
                )
                Files.setPosixFilePermissions(bridge, PosixFilePermissions.fromString("rwx------"))
                runBlocking {
                    withTimeout(30_000) {
                        val remote = HerdrSession.connect(LocalProcessTransport.start(config))
                        val local = HerdrSession.connect(LocalProcessTransport.start(desk.transportConfig()))
                        try {
                            val peerId = ServerStatusRpc.status(remote).core.id
                            assertTrue(MachineListRpc.list(local).machines.isEmpty())
                            val added =
                                MachineAddRpc.add(
                                    local,
                                    name = OptionalNullable.Value("rohan"),
                                    via = OptionalNullable.Value(bridge.toString()),
                                )
                            assertEquals(peerId, added.id)
                            assertEquals("rohan", added.name)
                            assertEquals(bridge.toString(), added.target)
                            assertEquals(Optional.Value(true), added.via)
                            val renamed = MachineRenameRpc.rename(local, "rohan", "vps")
                            assertEquals(peerId, renamed.id)
                            assertEquals(listOf("vps"), MachineListRpc.list(local).machines.map { it.name })
                            assertEquals("vps", MachineRmRpc.rm(local, "vps").removed)
                            assertTrue(MachineListRpc.list(local).machines.isEmpty())
                        } finally {
                            local.close()
                            remote.close()
                        }
                    }
                }
            }
        }
    }
}
