package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.MachineListRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRenameRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRmRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.OptionalNullableString
import jp.ydog.herdr.kt.rpc.generated.RpcDiscoverRpc
import jp.ydog.herdr.kt.rpc.generated.TemplatesRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private fun RpcException.kind(): String =
    data!!
        .jsonObject
        .getValue("kind")
        .jsonPrimitive.content

class PinnedCoreMachineReleaseTest {
    @Test
    fun machineLifecycleAndUnknownNames() {
        PinnedCoreFixture.start().use { peer ->
            peer.connect()
            PinnedCoreFixture.start().use { core ->
                val config = peer.transportConfig()
                val script = core.scratch.resolve("peer")
                val exports =
                    listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
                        .joinToString("\n") { "export $it='${config.environment.getValue(it)}'" }
                Files.writeString(
                    script,
                    """#!/bin/sh
$exports
exec '${config.executable}' connect
""",
                )
                Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"))
                runBlocking {
                    withTimeout(30_000) {
                        val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                        try {
                            assertTrue(MachineListRpc.list(session).machines.isEmpty())
                            val missing =
                                assertFailsWith<RpcException> { MachineConnectRpc.connect(session, "missing") }
                            assertEquals("machine_unknown", missing.kind())
                            val invalid = assertFailsWith<RpcException> { MachineAddRpc.add(session) }
                            assertEquals("invalid_params", invalid.kind())
                            val added =
                                MachineAddRpc.add(
                                    session,
                                    name = OptionalNullable.Value("peer"),
                                    via = OptionalNullable.Value(script.toString()),
                                )
                            assertEquals("peer", added.name)
                            assertEquals(script.toString(), added.target)
                            assertEquals(Optional.Value(true), added.via)
                            assertTrue(added.id.isNotBlank())
                            val connected = MachineConnectRpc.connect(session, "peer")
                            assertEquals(added.id, connected.id)
                            assertEquals("peer", connected.name)
                            assertEquals("connected", connected.state)
                            assertEquals(listOf("peer"), MachineListRpc.list(session).machines.map { it.name })
                            val renamed = MachineRenameRpc.rename(session, "peer", "other")
                            assertEquals(added.id, renamed.id)
                            assertEquals("other", renamed.name)
                            assertEquals(listOf("other"), MachineListRpc.list(session).machines.map { it.name })
                            assertEquals("other", MachineRmRpc.rm(session, "other").removed)
                            assertTrue(MachineListRpc.list(session).machines.isEmpty())
                            val gone = assertFailsWith<RpcException> { MachineRmRpc.rm(session, "other") }
                            assertEquals("machine_unknown", gone.kind())
                        } finally {
                            session.close()
                        }
                    }
                }
            }
        }
    }

    @Test
    fun templatesListReadsValidAndInvalidFixtures() {
        PinnedCoreFixture.start().use { core ->
            val dir = Files.createDirectories(core.scratch.resolve("config/herdr-core/templates"))
            Files.writeString(
                dir.resolve("good.md"),
                """---
                    |description: A worker
                    |command: echo hello
                    |---
                    |body
                    |
                """.trimMargin(),
            )
            Files.writeString(dir.resolve("bad.md"), "not frontmatter\n")
            Files.writeString(dir.resolve("ignored.txt"), "ignored")
            runBlocking {
                withTimeout(30_000) {
                    val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                    try {
                        val templates = TemplatesRpc.list(session).templates.associateBy { it.name }
                        assertEquals(setOf("good", "bad"), templates.keys)
                        val good = templates.getValue("good")
                        assertEquals("A worker", good.description)
                        assertEquals("echo hello", good.command)
                        assertEquals(OptionalNullableString.Omitted, good.error)
                        val bad = templates.getValue("bad")
                        assertEquals("", bad.command)
                        assertTrue((bad.error as OptionalNullableString.Value).value.contains("no frontmatter"))
                        Files.delete(dir.resolve("bad.md"))
                        Files.writeString(
                            dir.resolve("good.md"),
                            """---
                                |description: Changed
                                |command: echo changed
                                |---
                                |
                            """.trimMargin(),
                        )
                        val changed = TemplatesRpc.list(session).templates.single()
                        assertEquals("good", changed.name)
                        assertEquals("Changed", changed.description)
                        assertEquals("echo changed", changed.command)
                        Files.delete(dir.resolve("good.md"))
                        assertTrue(TemplatesRpc.list(session).templates.isEmpty())
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    @Test
    fun discoverReturnsThePinnedSchema() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                    try {
                        val discovered = RpcDiscoverRpc.discover(session)
                        assertEquals(CommittedSchema.document(), discovered)
                        assertNotEquals(kotlinx.serialization.json.JsonObject(emptyMap()), discovered)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }
}
