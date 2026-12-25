package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.DocEvent
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.protocol.JsonLineLimits
import jp.ydog.herdr.kt.rpc.generated.DocGetResult
import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.DocSetResult
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.Edit
import jp.ydog.herdr.kt.rpc.generated.FileEditRpc
import jp.ydog.herdr.kt.rpc.generated.FileReadResult
import jp.ydog.herdr.kt.rpc.generated.FileReadRpc
import jp.ydog.herdr.kt.rpc.generated.FileResult
import jp.ydog.herdr.kt.rpc.generated.FileWriteRpc
import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.SessionLimits
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreStorageContractTest {
    @Test
    fun docGetKeepsTombstoneAndChecksNameLength() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(60_000) {
                    val name = "a".repeat(32)
                    core.withSession { session ->
                        assertEquals(DocGetResult(JsonNull, 0u), DocGetRpc.get(session, name))
                        assertRpcError(-32602, "invalid_params") { DocGetRpc.get(session, name + "a") }
                        assertEquals(DocSetResult(1u), DocSetRpc.set(session, name, JsonPrimitive("present"), 0u))
                        assertEquals(DocSetResult(2u), DocSetRpc.set(session, name, JsonNull, 1u))
                    }
                    core.stopServer()
                    core.connect().close()
                    core.withSession { session ->
                        assertEquals(DocGetResult(JsonNull, 2u), DocGetRpc.get(session, name, OptionalNullable.Null))
                    }
                }
            }
        }

    @Test
    fun docSetEnforcesSerializedSizeAndEmitsSuccessfulVersions() =
        withCore(framed = true) { _, session ->
            val name = "notes"
            val events = Events.subscribe(session, docs = listOf(name))
            val largest = JsonPrimitive("x".repeat(MIB - 2))
            val tooLarge = JsonPrimitive("x".repeat(MIB - 1))
            assertEquals(DocSetResult(1u), DocSetRpc.set(session, name, largest, 0u))
            assertRpcError(-32602, "invalid_params") { DocSetRpc.set(session, name, tooLarge, 1u) }
            assertRpcError(-32602, "invalid_params") { DocSetRpc.set(session, "bad/name", JsonNull, 0u) }
            assertRpcError(-32000, "conflict") { DocSetRpc.set(session, name, JsonNull, ULong.MAX_VALUE) }
            assertEquals(DocGetResult(largest, 1u), DocGetRpc.get(session, name))
            assertEquals(DocSetResult(2u), DocSetRpc.set(session, name, JsonNull, 1u, OptionalNullable.Null))
            assertEquals(DocGetResult(JsonNull, 2u), DocGetRpc.get(session, name))
            withTimeout(10_000) {
                val written = assertIs<DocEvent>(events.receive())
                val deleted = assertIs<DocEvent>(events.receive())
                assertEquals(listOf(name, name), listOf(written.name, deleted.name))
                assertEquals(listOf(1uL, 2uL), listOf(written.version, deleted.version))
                assertEquals(written.seq + 1u, deleted.seq)
            }
        }

    @Test
    fun docSetRejectsStaleVersionsAfterAnotherClientUpdatesAndDeletes() =
        withCore(framed = true) { core, reader ->
            val name = "notes"
            val original = JsonPrimitive("original")
            val winner = JsonPrimitive("winning update")
            val stale = JsonPrimitive("stale write")
            assertEquals(DocSetResult(1u), DocSetRpc.set(reader, name, original, 0u))
            val beforeUpdate = DocGetRpc.get(reader, name)
            assertEquals(DocGetResult(original, 1u), beforeUpdate)
            core.withSession { writer ->
                assertEquals(DocSetResult(2u), DocSetRpc.set(writer, name, winner, beforeUpdate.version))
                assertRpcError(-32000, "conflict") { DocSetRpc.set(reader, name, stale, beforeUpdate.version) }

                val beforeDelete = DocGetRpc.get(reader, name)
                assertEquals(DocGetResult(winner, 2u), beforeDelete)
                assertEquals(DocSetResult(3u), DocSetRpc.set(writer, name, JsonNull, beforeDelete.version))
                assertRpcError(-32000, "conflict") { DocSetRpc.set(reader, name, stale, beforeDelete.version) }
                assertRpcError(-32000, "conflict") { DocSetRpc.set(reader, name, stale, 0u) }
                assertEquals(DocGetResult(JsonNull, 3u), DocGetRpc.get(reader, name))
            }
        }

    @Test
    fun competingClientsCanWriteOneDocumentVersionOnlyOnce() =
        withCore(framed = true) { core, first ->
            core.withSession(framed = true) { second ->
                coroutineScope {
                    val start = CompletableDeferred<Unit>()
                    val ready = Channel<Unit>(2)
                    val values = listOf(JsonPrimitive(0), JsonPrimitive(1))
                    val attempts =
                        listOf(first, second).zip(values).map { (session, value) ->
                            async {
                                ready.send(Unit)
                                start.await()
                                try {
                                    Result.success(DocSetRpc.set(session, "app", value, 0u))
                                } catch (error: RpcException) {
                                    if (error.code != -32000 ||
                                        error.data?.jsonObject?.get("kind") != JsonPrimitive("conflict")
                                    ) {
                                        throw error
                                    }
                                    Result.failure(error)
                                }
                            }
                        }
                    repeat(2) { ready.receive() }
                    start.complete(Unit)
                    val results = attempts.map { it.await() }
                    assertEquals(1, results.count { it.getOrNull() == DocSetResult(1u) })
                    assertEquals(1, results.count { it.isFailure })
                }
            }
        }

    @Test
    fun docSetRejectsMatchingExhaustedVersionWithoutMutation() =
        PinnedCoreFixture.start().use { core ->
            val docs = core.documentStore
            Files.createDirectories(docs.parent)
            Files.writeString(docs, """{"notes":{"value":"seed","version":${ULong.MAX_VALUE - 1u}}}""")
            runBlocking {
                withTimeout(60_000) {
                    core.withSession(framed = true) { session ->
                        val events = Events.subscribe(session, docs = listOf("notes", "other"))
                        val original = JsonPrimitive("last write")
                        assertEquals(
                            DocSetResult(ULong.MAX_VALUE),
                            DocSetRpc.set(session, "notes", original, ULong.MAX_VALUE - 1u),
                        )
                        val written = withTimeout(10_000) { assertIs<DocEvent>(events.receive()) }
                        assertEquals("notes", written.name)
                        assertEquals(ULong.MAX_VALUE, written.version)
                        val atMax = DocGetResult(original, ULong.MAX_VALUE)
                        assertEquals(atMax, DocGetRpc.get(session, "notes"))
                        val persisted = Files.readAllBytes(docs)

                        val error =
                            assertFailsWith<RpcException> {
                                DocSetRpc.set(session, "notes", JsonNull, atMax.version)
                            }
                        assertEquals(-32603, error.code)
                        assertEquals("document version exhausted", error.message)
                        assertEquals(
                            JsonObject(mapOf("kind" to JsonPrimitive("internal"), "hint" to JsonPrimitive(""))),
                            error.data,
                        )
                        assertEquals(atMax, DocGetRpc.get(session, "notes"))
                        assertContentEquals(persisted, Files.readAllBytes(docs))

                        assertEquals(DocSetResult(1u), DocSetRpc.set(session, "other", original, 0u))
                        val next = withTimeout(10_000) { assertIs<DocEvent>(events.receive()) }
                        assertEquals("other", next.name)
                        assertEquals(written.seq + 1u, next.seq)
                    }
                }
            }
        }

    @Test
    fun docSetRollsBackWhenAtomicSaveFails() =
        withCore(framed = true) { core, session ->
            val events = Events.subscribe(session, docs = listOf("notes", "new", "recovered"))
            val original = JsonPrimitive("original")
            val next = JsonPrimitive("next")
            assertEquals(DocSetResult(1u), DocSetRpc.set(session, "notes", original, 0u))
            val written = withTimeout(10_000) { assertIs<DocEvent>(events.receive()) }

            val docs = core.documentStore
            val persisted = Files.readAllBytes(docs)
            val obstacle = Files.createDirectory(docs.resolveSibling("docs.tmp"))
            try {
                assertRpcError(-32603, "internal") { DocSetRpc.set(session, "notes", next, 1u) }
                assertRpcError(-32603, "internal") { DocSetRpc.set(session, "new", next, 0u) }
                assertEquals(DocGetResult(original, 1u), DocGetRpc.get(session, "notes"))
                assertEquals(DocGetResult(JsonNull, 0u), DocGetRpc.get(session, "new"))
                assertContentEquals(persisted, Files.readAllBytes(docs))
            } finally {
                Files.delete(obstacle)
            }

            assertEquals(DocSetResult(1u), DocSetRpc.set(session, "recovered", next, 0u))
            val recovered = withTimeout(10_000) { assertIs<DocEvent>(events.receive()) }
            assertEquals(written.seq + 1u, recovered.seq)
            assertEquals("recovered", recovered.name)
            assertEquals(1uL, recovered.version)
            assertEquals(DocSetResult(2u), DocSetRpc.set(session, "notes", next, 1u))
        }

    @Test
    fun fileReadDefaultsPathsAndErrors() =
        withCore { core, session ->
            val path = core.scratch.resolve("notes.txt")
            Files.writeString(path, "one\ntwo\n")
            val whole = FileReadResult("one\ntwo\n", 1u, 2u, 2u)
            assertEquals(
                whole,
                FileReadRpc.read(
                    session,
                    path.toString(),
                    cwd = OptionalNullable.Null,
                    limit = OptionalNullable.Null,
                    offset = OptionalNullable.Null,
                    on = OptionalNullable.Null,
                ),
            )
            assertEquals(
                whole,
                FileReadRpc.read(session, "notes.txt", cwd = OptionalNullable.Value(core.scratch.toString())),
            )
            assertEquals(
                whole,
                FileReadRpc.read(session, path.toString(), cwd = OptionalNullable.Value("/nonexistent")),
            )
            assertEquals(
                FileReadResult("", 1u, 0u, 2u),
                FileReadRpc.read(session, path.toString(), limit = OptionalNullable.Value(0u)),
            )
            assertRpcError(-32000, "not_found") {
                FileReadRpc.read(session, core.scratch.resolve("missing").toString())
            }
            val binary = core.scratch.resolve("binary")
            Files.write(binary, byteArrayOf(-1, -2))
            assertRpcError(-32000, "not_text") { FileReadRpc.read(session, binary.toString()) }
            assertRpcError(-32602, "invalid_params") { FileReadRpc.read(session, core.scratch.toString()) }
        }

    @Test
    fun fileReadAndEditRejectOversizedSource() =
        withCore { core, session ->
            val path = core.scratch.resolve("large.txt")
            val cap = 64L * MIB
            RandomAccessFile(path.toFile(), "rw").use { it.setLength(cap) }
            assertEquals(
                FileReadResult("", 1u, 0u, 1u),
                FileReadRpc.read(session, path.toString(), limit = OptionalNullable.Value(0u)),
            )
            RandomAccessFile(path.toFile(), "rw").use { it.setLength(cap + 1) }
            assertRpcError(-32602, "invalid_params") {
                FileReadRpc.read(session, path.toString(), limit = OptionalNullable.Value(0u))
            }
            assertRpcError(-32602, "invalid_params") {
                FileEditRpc.edit(session, listOf(Edit("\u0000", "X")), path.toString())
            }
            assertEquals(cap + 1, Files.size(path))
        }

    @Test
    fun fileWriteFollowsLinksAndKeepsOldReader() =
        withCore { core, session ->
            val link = core.scratch.resolve("link")
            val target = core.scratch.resolve("nested/bytes.bin")
            val bytes = byteArrayOf(0, 1, -1)
            Files.createSymbolicLink(link, core.scratch.relativize(target))
            assertEquals(FileResult(target.toString(), 3u), FileWriteRpc.write(session, base64(bytes), "link"))
            val mode = PosixFilePermissions.fromString("rw-r-----")
            Files.setPosixFilePermissions(target, mode)
            Files.newInputStream(target).use { oldReader ->
                assertEquals(
                    FileResult(target.toString(), 0u),
                    FileWriteRpc.write(session, "", "link", cwd = OptionalNullable.Null, on = OptionalNullable.Null),
                )
                assertContentEquals(bytes, oldReader.readAllBytes())
            }
            assertEquals(0L, Files.size(target))
            assertEquals(mode, Files.getPosixFilePermissions(target))
            assertTrue(Files.isSymbolicLink(link))
        }

    @Test
    fun fileWriteEnforcesRawSizeAndLeavesFileOnErrors() =
        withCore { core, session ->
            val path = core.scratch.resolve("bytes.bin")
            val bytes = ByteArray(8 * MIB) { (it % 251).toByte() }
            assertEquals(
                FileResult(path.toString(), bytes.size.toULong()),
                FileWriteRpc.write(session, base64(bytes), path.toString()),
            )
            assertRpcError(-32602, "invalid_params") { FileWriteRpc.write(session, "!not base64!", path.toString()) }
            assertRpcError(-32602, "invalid_params") {
                FileWriteRpc.write(session, base64(bytes + 0.toByte()), path.toString())
            }
            val directory = Files.createDirectory(core.scratch.resolve("directory"))
            assertRpcError(-32000, "io") { FileWriteRpc.write(session, "YQ==", directory.toString()) }
            assertTrue(Files.isDirectory(directory))
            assertTrue(Files.list(directory).use { it.findAny().isEmpty })
            assertContentEquals(bytes, Files.readAllBytes(path))
        }

    @Test
    fun fileEditPreservesLinkAndRejectsWrongKinds() =
        withCore { core, session ->
            val link = core.scratch.resolve("link")
            val target = Files.writeString(core.scratch.resolve("text"), "alpha\r\nbeta")
            val binary = Files.write(core.scratch.resolve("binary"), byteArrayOf(-1))
            val mode = PosixFilePermissions.fromString("rw-r-----")
            Files.createSymbolicLink(link, target.fileName)
            Files.setPosixFilePermissions(target, mode)
            val edits = listOf(Edit("beta", ""), Edit("alpha", "café"))
            Files.newInputStream(target).use { oldReader ->
                assertEquals(
                    FileResult(target.toString(), 7u),
                    FileEditRpc.edit(session, edits, "link", OptionalNullable.Null),
                )
                assertEquals("alpha\r\nbeta", oldReader.readAllBytes().decodeToString())
            }
            assertEquals("café\r\n", Files.readString(target))
            assertEquals(mode, Files.getPosixFilePermissions(target))
            assertTrue(Files.isSymbolicLink(link))
            val missing = core.scratch.resolve("missing")
            assertRpcError(-32000, "not_found") { FileEditRpc.edit(session, edits, missing.toString()) }
            assertRpcError(-32000, "not_text") { FileEditRpc.edit(session, edits, binary.toString()) }
            assertRpcError(-32602, "invalid_params") { FileEditRpc.edit(session, edits, core.scratch.toString()) }
            assertTrue(Files.notExists(missing))
            assertContentEquals(byteArrayOf(-1), Files.readAllBytes(binary))
        }

    @Test
    fun storageRoutesToPeerAndReportsUnknownMachine() {
        try {
            checkStorageRoutesToPeerAndReportsUnknownMachine()
        } catch (failure: AssertionError) {
            try {
                val diagnostic = "Storage assertion: ${failure.message}\n"
                java.io.FileOutputStream(java.io.FileDescriptor.err).write(diagnostic.toByteArray())
            } catch (_: Throwable) {
                // Diagnostics must not replace the assertion failure.
            }
            throw failure
        }
    }

    @Suppress("LongMethod")
    private fun checkStorageRoutesToPeerAndReportsUnknownMachine() =
        PinnedCoreFixture.start().use { peer ->
            peer.connect().close()
            withCore { core, session ->
                val config = peer.transportConfig()
                val route = core.scratch.resolve("peer-route")
                val exports =
                    listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
                        .joinToString("\n") { "export $it=${shellQuote(config.environment.getValue(it))}" }
                Files.writeString(
                    route,
                    """#!/bin/sh
                    |$exports
                    |exec ${shellQuote(config.executable)} connect
                    |
                    """.trimMargin(),
                )
                Files.setPosixFilePermissions(route, PosixFilePermissions.fromString("rwx------"))
                val alias = "storage-peer"
                val remote = OptionalNullable.Value(alias)
                MachineAddRpc.add(session, name = remote, via = OptionalNullable.Value(shellQuote(route.toString())))
                MachineConnectRpc.connect(session, alias)

                val missing = OptionalNullable.Value("missing-machine")
                val path = "notes.txt"
                val edits = listOf(Edit("one", "two"))
                val value = Json.parseToJsonElement("""{"nested":["peer/t3",null]}""")
                assertRpcError(-32000, "machine_unknown", "missing doc get") {
                    DocGetRpc.get(session, "notes", missing)
                }
                assertRpcError(-32000, "machine_unknown", "missing doc set") {
                    DocSetRpc.set(session, "notes", value, 0u, missing)
                }
                assertRpcError(-32000, "machine_unknown", "missing file read") {
                    FileReadRpc.read(session, path, on = missing)
                }
                assertRpcError(-32000, "machine_unknown", "missing file write") {
                    FileWriteRpc.write(session, "", path, on = missing)
                }
                assertRpcError(-32000, "machine_unknown", "missing file edit") {
                    FileEditRpc.edit(session, edits, path, on = missing)
                }

                assertEquals(DocSetResult(1u), DocSetRpc.set(session, "notes", value, 0u, remote), "remote doc set")
                assertEquals(DocGetResult(value, 1u), DocGetRpc.get(session, "notes", remote), "remote doc get")
                assertEquals(DocGetResult(JsonNull, 0u), DocGetRpc.get(session, "notes"), "local doc get")
                val remotePath = peer.scratch.resolve("home").resolve(path)
                assertEquals(
                    FileResult(remotePath.toString(), 4u),
                    FileWriteRpc.write(session, "b25lCg==", path, on = remote),
                    "remote file write result",
                )
                assertEquals("one\n", Files.readString(remotePath), "remote file contents after write")
                assertEquals(
                    FileResult(remotePath.toString(), 4u),
                    FileEditRpc.edit(session, edits, path, on = remote),
                    "remote file edit",
                )
                assertEquals("two\n", Files.readString(remotePath), "remote file contents after edit")
                assertEquals(
                    FileReadResult("two\n", 1u, 1u, 1u),
                    FileReadRpc.read(session, path, on = remote),
                    "remote file read",
                )
                assertTrue(
                    Files.notExists(core.scratch.resolve(path)),
                    "local file: expected absent, observed present or indeterminate",
                )
            }
        }

    private fun withCore(
        framed: Boolean = false,
        block: suspend (PinnedCoreFixture, HerdrSession) -> Unit,
    ) {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(60_000) {
                    core.withSession(framed) { block(core, it) }
                }
            }
        }
    }

    private suspend fun PinnedCoreFixture.withSession(
        framed: Boolean = false,
        block: suspend (HerdrSession) -> Unit,
    ) {
        val config = transportConfig()
        val isolated =
            LocalProcessConfig(config.executable, config.arguments, config.environment, workingDirectory = scratch)
        val session =
            HerdrSession.connect(
                LocalProcessTransport.start(isolated),
                framed = framed,
                limits = SessionLimits(jsonLine = JsonLineLimits(maxLineBytes = 12 * MIB)),
            )
        try {
            block(session)
        } finally {
            session.close()
        }
    }

    private suspend fun assertRpcError(
        code: Int,
        kind: String,
        step: String? = null,
        block: suspend () -> Unit,
    ) {
        val error = assertFailsWith<RpcException>(step) { block() }
        assertEquals(code, error.code, step)
        assertEquals(JsonPrimitive(kind), assertNotNull(error.data, step).jsonObject["kind"], step)
    }

    private fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private companion object {
        const val MIB = 1024 * 1024
    }
}
