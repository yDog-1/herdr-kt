package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.OptionalNullableString
import jp.ydog.herdr.kt.rpc.generated.RpcDiscoverRpc
import jp.ydog.herdr.kt.rpc.generated.ServerRestartRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStopRpc
import jp.ydog.herdr.kt.rpc.generated.TemplateInfo
import jp.ydog.herdr.kt.rpc.generated.TemplatesRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

class PinnedCoreServerRpcContractTest {
    @Test
    fun coreIdentitySurvivesStopAndFixtureManagedRestart() =
        withCore { core ->
            val caller = core.transport()
            val first =
                HerdrSession.connect(caller).using { session ->
                    val status = ServerStatusRpc.status(session)
                    assertEquals(32, status.core.id.length)
                    assertTrue(status.core.name.isNotEmpty())
                    assertTrue(ServerStopRpc.stop(session).stopped)
                    assertEquals(0, caller.awaitExit())
                    status
                }
            core.open().using { replacement ->
                val second = ServerStatusRpc.status(replacement)
                assertEquals(first.core.id, second.core.id)
                assertNotEquals(first.pid, second.pid)
            }
        }

    @Test
    fun stopAcknowledgesCallerAndClosesBothConnections() =
        withCore { core ->
            val caller = core.transport()
            val observer = core.transport()
            val (acknowledged, old) =
                HerdrSession.connect(caller, framed = true).using { session ->
                    HerdrSession.connect(observer).using { watching ->
                        val initial = ServerStatusRpc.status(session)
                        assertEquals(0uL, initial.live)
                        assertEquals(0uL, initial.finished)
                        val terminal = runTerminal(session)
                        val running = ServerStatusRpc.status(session)
                        val pid = running.pid
                        assertEquals(1uL, running.live)
                        assertEquals(0uL, running.finished)
                        assertEquals(pid, ServerStatusRpc.status(watching).pid)
                        assertEquals("live", TerminalGetRpc.get(watching, terminal).state)
                        val stopped = ServerStopRpc.stop(session).stopped
                        assertEquals(0, caller.awaitExit())
                        assertEquals(0, observer.awaitExit())
                        stopped to (pid to terminal)
                    }
                }
            core.open().using { replacement ->
                val status = ServerStatusRpc.status(replacement)
                assertNotEquals(old.first, status.pid)
                assertEquals(0uL, status.live)
                assertEquals(1uL, status.finished)
                val stopped = TerminalGetRpc.get(replacement, old.second)
                assertEquals("finished", stopped.state)
                assertEquals(OptionalNullable.Value("server_stop"), stopped.reason)
                assertTrue(acknowledged, "stop must acknowledge on the caller connection")
            }
        }

    @Test
    fun readsFinishedOutputAndGetsNextTerminalIdAfterStop() =
        withCore { core ->
            val caller = core.transport()
            val finished =
                HerdrSession.connect(caller).using { session ->
                    val terminal =
                        TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", "echo bye"))).address
                    assertTrue(TerminalWaitRpc.wait(session, terminal = OptionalNullable.Value(terminal)).ended)
                    runTerminal(session)
                    assertTrue(ServerStopRpc.stop(session).stopped)
                    assertEquals(0, caller.awaitExit())
                    terminal
                }
            core.open().using { replacement ->
                val read = TerminalReadRpc.read(replacement, finished, lines = Optional.Value(100uL))
                assertTrue(read.text.contains("bye"), "finished output after stop: ${read.text}")
                assertEquals("t3", TerminalRunRpc.run(replacement, argv = Optional.Value(listOf("true"))).address)
            }
        }

    @Test
    fun plainStopParksKeptTerminalForANewShellAndPreservesFinishedTerminal() =
        withCore { core ->
            val caller = core.transport()
            val (kept, oldPid, finished) =
                HerdrSession.connect(caller).using { session ->
                    val kept =
                        TerminalRunRpc
                            .run(
                                session,
                                argv = Optional.Value(listOf("sleep", "60")),
                                keep = Optional.Value(true),
                            ).address
                    val oldPid = assertIs<OptionalNullable.Value<UInt>>(TerminalGetRpc.get(session, kept).pid).value
                    val finished =
                        TerminalRunRpc
                            .run(
                                session,
                                argv = Optional.Value(listOf("sh", "-c", "exit 7")),
                                keep = Optional.Value(true),
                            ).address
                    val exit = TerminalWaitRpc.wait(session, terminal = OptionalNullable.Value(finished))
                    assertEquals(OptionalNullable.Value(7), exit.exitCode)
                    assertTrue(ServerStopRpc.stop(session).stopped)
                    assertEquals(0, caller.awaitExit())
                    Triple(kept, oldPid, finished)
                }

            val config = Files.createDirectories(core.scratch.resolve("config/herdr-core")).resolve("config.toml")
            Files.writeString(config, "shell = []\n")
            core.open().using { replacement ->
                val parked = TerminalGetRpc.get(replacement, kept)
                assertEquals("live", parked.state)
                assertEquals(Optional.Value(true), parked.keep)
                assertEquals(OptionalNullable.Null, parked.pid)
                assertEquals(OptionalNullable.Value("server_stop"), parked.reason)

                val exited = TerminalGetRpc.get(replacement, finished)
                assertEquals("finished", exited.state)
                assertEquals(OptionalNullable.Value("exited"), exited.reason)
                assertEquals(OptionalNullable.Value(7), exited.exitCode)

                val pendingConfig = Files.createTempFile(config.parent, "config-", ".tmp")
                Files.writeString(pendingConfig, """shell = ["sh", "-i"]""")
                Files.move(pendingConfig, config, ATOMIC_MOVE, REPLACE_EXISTING)
                withTimeout(10_000) {
                    var recovered = TerminalGetRpc.get(replacement, kept)
                    while (recovered.pid !is OptionalNullable.Value) {
                        delay(25)
                        recovered = TerminalGetRpc.get(replacement, kept)
                    }
                    assertEquals("live", recovered.state)
                    assertEquals(listOf("sh", "-i"), recovered.argv)
                    assertNotEquals(oldPid, assertIs<OptionalNullable.Value<UInt>>(recovered.pid).value)
                }
            }
        }

    @Test
    fun stopWhileCoreIsRestartingReturnsUnavailable() =
        withCore { core ->
            val restarting = core.transport()
            val caller = core.transport()
            HerdrSession.connect(restarting).using { initiator ->
                HerdrSession.connect(caller, framed = true).using { session ->
                    val terminal = runTerminal(session)
                    val before = TerminalGetRpc.get(session, terminal)
                    assertIs<OptionalNullable.Value<UInt>>(before.pid)

                    // Hold the handoff open in the isolated registry writer, not the RPC connections.
                    val namespace = core.transportConfig().environment.getValue("HC_SESSION")
                    val fifo = core.scratch.resolve("state/herdr-core/$namespace/terminals.tmp")
                    val mkfifo = ProcessBuilder("mkfifo", fifo.toString()).start()
                    if (!mkfifo.waitFor(5, SECONDS)) {
                        mkfifo.destroyForcibly()
                        error("Timed out creating $fifo")
                    }
                    check(mkfifo.exitValue() == 0) { "Could not create $fifo" }
                    try {
                        assertTrue(ServerRestartRpc.restart(initiator).stopped)
                        val error = withTimeout(5_000) { assertFailsWith<RpcException> { ServerStopRpc.stop(session) } }
                        assertEquals(-32000, error.code)
                        assertEquals("the core is restarting", error.message)
                        val data = error.data?.jsonObject
                        assertEquals("unavailable", data?.get("kind")?.jsonPrimitive?.content)
                        assertEquals("run it again once it has restarted", data?.get("hint")?.jsonPrimitive?.content)
                    } finally {
                        // Restore the registry path and unblock any writer waiting to open the FIFO.
                        val released = Files.move(fifo, core.scratch.resolve("handoff-fifo"))
                        FileChannel.open(released, READ, WRITE).use { }
                    }
                    assertEquals(0, restarting.awaitExit())
                    core.open().using { replacement ->
                        val after = TerminalGetRpc.get(replacement, terminal)
                        assertEquals("live", after.state)
                        assertEquals(before.pid, after.pid)
                    }
                }
            }
        }

    @Test
    fun statusReportsIdentityUptimeHolderAndInstallMetadata() {
        val installs =
            listOf(
                "plain/bin" to OptionalNullable.Null,
                "mise/installs/herdr-core/0.1.23/bin" to OptionalNullable.Value("mise"),
            )
        val environment = mapOf("PATH" to "/run/current-system/sw/bin:/usr/bin:/bin", "LANG" to "C")
        for ((directory, origin) in installs) {
            PinnedCoreFixture.start(baseEnvironment = environment).use { core ->
                runBlocking {
                    withTimeout(25_000) { assertStatus(core, directory, origin) }
                }
            }
        }
    }

    private suspend fun assertStatus(
        core: PinnedCoreFixture,
        directory: String,
        origin: OptionalNullable<String>,
    ) {
        val config = core.transportConfig()
        val bin = Files.createDirectories(core.scratch.resolve(directory))
        val executable = Files.copy(Path.of(config.executable).toRealPath(), bin.resolve("hc"), COPY_ATTRIBUTES)
        val installedConfig = LocalProcessConfig(executable.toString(), config.arguments, config.environment)
        val started = TimeSource.Monotonic.markNow()
        val transport = LocalProcessTransport.start(installedConfig)
        HerdrSession.connect(transport, framed = true).using { session ->
            val hello = HelloRpc.result(session)
            val initial = ServerStatusRpc.status(session)
            assertEquals(1u, hello.generation)
            assertEquals("0.1.23", initial.version)
            assertEquals(hello.version, initial.version)
            assertEquals(hello.core, initial.core)
            assertTrue(initial.core.id.isNotBlank())
            assertTrue(initial.core.name.isNotBlank())
            assertTrue(initial.pid > 0u)
            assertEquals(origin, initial.installedBy)
            assertEquals(OptionalNullable.Null, initial.keepsRunningAfterLogout)
            assertEquals(OptionalNullable.Null, initial.logoutLingerUser)
            assertEquals(OptionalNullable.Null, initial.holder)
            assertEquals(emptyList(), initial.holders)

            runTerminal(session)
            delay(20) // Advance Core's millisecond uptime clock before the second sample.
            val running = ServerStatusRpc.status(session)
            assertEquals(initial.pid, running.pid)
            assertTrue(running.uptimeMs > initial.uptimeMs)
            assertTrue(running.uptimeMs <= started.elapsedNow().inWholeMilliseconds.toULong())
            val current = running.holders.single()
            assertEquals(OptionalNullable.Value(current), running.holder)
            assertTrue(current.current)
            assertTrue(current.pid > 0u)
            assertNotEquals(running.pid, current.pid)
            assertTrue(current.instance.isNotBlank())
            assertEquals(1uL, current.terminals)
        }
    }

    @Test
    fun templatesListsInNameOrderWithoutRunningCommands() =
        withCore { core ->
            core.open().using { session ->
                assertEquals(emptyList(), TemplatesRpc.list(session).templates, "no directory means an empty list")
                val dir = Files.createDirectories(core.scratch.resolve("config/herdr-core/templates"))
                val marker = core.scratch.resolve("never-ran")
                val command = "touch ${shellQuote(marker.toString())}"
                writeTemplate(dir.resolve("zebra.md"), "Zebra role", command)
                Files.writeString(dir.resolve("broken.md"), "Missing frontmatter\n")
                writeTemplate(dir.resolve(".hidden.md"), "Hidden role", "echo hidden")
                writeTemplate(dir.resolve("alpha.md"), "Alpha role", "echo alpha")
                Files.writeString(dir.resolve("ignored.txt"), "Not a template\n")
                val templates = TemplatesRpc.list(session).templates
                assertEquals(listOf(".hidden", "alpha", "broken", "zebra"), templates.map { it.name })
                assertEquals(TemplateInfo(".hidden", "", "", OptionalNullableString.Value("unreadable")), templates[0])
                assertEquals(TemplateInfo("alpha", "Alpha role", "echo alpha"), templates[1])
                val broken = templates[2]
                assertEquals("", broken.command)
                assertEquals("", broken.description)
                assertTrue(assertIs<OptionalNullableString.Value>(broken.error).value.contains("frontmatter"))
                assertEquals(TemplateInfo("zebra", "Zebra role", command), templates.last())
                assertFalse(Files.exists(marker), "listing reports the command without executing it")
                Files.delete(dir.resolve("broken.md"))
                Files.delete(dir.resolve(".hidden.md"))
                writeTemplate(dir.resolve("alpha.md"), "Changed role", "echo changed")
                val changed = TemplatesRpc.list(session).templates
                assertEquals(TemplateInfo("alpha", "Changed role", "echo changed"), changed.first())
                Files.delete(dir.resolve("alpha.md"))
                Files.delete(dir.resolve("zebra.md"))
                assertEquals(emptyList(), TemplatesRpc.list(session).templates)
            }
        }

    @Test
    fun discoverReturnsPinnedOpenRpcInBothModes() =
        withCore { core ->
            val expected = pinnedDocument()
            for (framed in listOf(false, true)) {
                core.open(framed).using { session ->
                    val actual = RpcDiscoverRpc.discover(session).jsonObject
                    assertEquals(expected.jsonObject.keys, actual.keys)
                    assertEquals(expected.jsonObject["openrpc"], actual["openrpc"])
                    for ((field, value) in expected.jsonObject) {
                        assertEquals(value, actual[field], "OpenRPC $field (framed=$framed)")
                    }
                }
            }
        }

    private fun writeTemplate(
        path: Path,
        description: String,
        command: String,
    ) {
        Files.writeString(
            path,
            """
            ---
            description: $description
            command: $command
            ---
            Notes
            """.trimIndent(),
        )
    }

    private fun pinnedDocument() = Json.parseToJsonElement(Files.readString(Path.of("schema/hc.openrpc.json")))

    private suspend fun runTerminal(session: HerdrSession): String =
        TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "60"))).address

    private fun withCore(block: suspend (PinnedCoreFixture) -> Unit) {
        PinnedCoreFixture.start().use { core ->
            runBlocking { withTimeout(25_000) { block(core) } }
        }
    }

    private fun PinnedCoreFixture.transport() = LocalProcessTransport.start(transportConfig())

    private suspend fun PinnedCoreFixture.open(framed: Boolean = false) = HerdrSession.connect(transport(), framed)

    private suspend inline fun <T> HerdrSession.using(block: (HerdrSession) -> T): T {
        try {
            return block(this)
        } finally {
            close()
        }
    }
}
