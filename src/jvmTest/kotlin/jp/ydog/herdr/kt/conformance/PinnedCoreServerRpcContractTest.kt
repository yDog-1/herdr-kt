package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.OptionalNullableString
import jp.ydog.herdr.kt.rpc.generated.RpcDiscoverRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStopRpc
import jp.ydog.herdr.kt.rpc.generated.TemplateInfo
import jp.ydog.herdr.kt.rpc.generated.TemplatesRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

class PinnedCoreServerRpcContractTest {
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
