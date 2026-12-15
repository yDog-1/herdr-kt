package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Empty
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalPutAbortRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutBeginRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutChunkRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutFinishRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PinnedCoreUploadRpcProofTest {
    @Test
    fun wholePutWorksInPlainAndFramedModes() {
        for (framed in listOf(false, true)) {
            withSession(framed) { core, session, terminal ->
                val data = byteArrayOf(0, 1, -1, 42)
                val result = TerminalPutRpc.put(session, encode(data), "file.bin", terminal)
                assertEquals(4uL, result.bytes)
                val stage =
                    core.scratch
                        .resolve("state/herdr-core")
                        .resolve(core.transportConfig().environment.getValue("HC_SESSION"))
                        .resolve("files")
                        .resolve(terminal)
                val path = Path.of(result.path)
                assertEquals(stage.resolve("file.bin"), path)
                assertTrue(path.toRealPath().startsWith(core.scratch.toRealPath()))
                assertContentEquals(data, Files.readAllBytes(path))
                val second = TerminalPutRpc.put(session, encode(byteArrayOf(9)), "file.bin", terminal)
                val secondPath = Path.of(second.path)
                assertEquals(stage.resolve("file-2.bin"), secondPath)
                assertTrue(path.toRealPath().startsWith(core.scratch.toRealPath()))
                assertContentEquals(data, Files.readAllBytes(path))
                assertTrue(secondPath.toRealPath().startsWith(core.scratch.toRealPath()))
                assertContentEquals(byteArrayOf(9), Files.readAllBytes(secondPath))
                assertKind("invalid_params") { TerminalPutRpc.put(session, "%%%", "bad", terminal) }
            }
        }
    }

    @Test
    fun wholePutRejectsMissingTerminal() {
        for (framed in listOf(false, true)) {
            withSession(framed) { _, session, _ ->
                val error =
                    assertFailsWith<RpcException> {
                        TerminalPutRpc.put(session, encode(byteArrayOf(1)), "missing.bin", "t999999999")
                    }
                assertEquals(-32000, error.code)
                assertEquals(
                    "not_found",
                    error.data!!
                        .jsonObject
                        .getValue("kind")
                        .jsonPrimitive.content,
                )
            }
        }
    }

    @Test
    fun chunkedFailuresPreserveAcceptedBytesAndFinishOnce() {
        withSession(true) { core, session, terminal ->
            val handle = "aaaaaaaaaaaaaaaa"
            assertEquals(handle, TerminalPutBeginRpc.putBegin(session, 6u, "piece.bin", terminal, handle).transfer)
            assertKind("invalid_params") {
                TerminalPutBeginRpc.putBegin(session, 6u, "duplicate.bin", terminal, handle)
            }
            assertKind("invalid_params") { TerminalPutChunkRpc.putChunk(session, "YWJj", 1u, handle) }
            assertKind("invalid_params") { TerminalPutChunkRpc.putChunk(session, "%%%", 0u, handle) }
            assertEquals(3uL, TerminalPutChunkRpc.putChunk(session, "YWJj", 0u, handle).bytes)
            assertKind("invalid_params") { TerminalPutChunkRpc.putChunk(session, "ZGVmZw==", 3u, handle) }
            assertEquals(6uL, TerminalPutChunkRpc.putChunk(session, "ZGVm", 3u, handle).bytes)
            val result = TerminalPutFinishRpc.putFinish(session, handle)
            assertEquals(6uL, result.bytes)
            val path = Path.of(result.path)
            assertTrue(path.toRealPath().startsWith(core.scratch.toRealPath()))
            assertEquals("piece.bin", path.fileName.toString())
            assertContentEquals("abcdef".toByteArray(), Files.readAllBytes(path))
            assertKind("not_found") { TerminalPutFinishRpc.putFinish(session, handle) }

            val early = "bbbbbbbbbbbbbbbb"
            TerminalPutBeginRpc.putBegin(session, 6u, "early.bin", terminal, early)
            TerminalPutChunkRpc.putChunk(session, "YWJj", 0u, early)
            assertKind("invalid_params") { TerminalPutFinishRpc.putFinish(session, early) }
            assertKind("not_found") { TerminalPutChunkRpc.putChunk(session, "ZGVm", 3u, early) }
            assertFalse(Files.exists(path.resolveSibling("early.bin")))
            assertEquals(Empty(), TerminalPutAbortRpc.putAbort(session, early))
            assertEquals(Empty(), TerminalPutAbortRpc.putAbort(session, early))
            assertKind("invalid_params") { TerminalPutAbortRpc.putAbort(session, "not-hex") }
        }
    }

    @Test
    fun closingOwnerRemovesUnfinishedUploadWithoutPublication() {
        withSession(true) { core, survivor, terminal ->
            val owner = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
            try {
                val handle = "deadbeefdeadbeef"
                val stage =
                    core.scratch
                        .resolve("state/herdr-core")
                        .resolve(core.transportConfig().environment.getValue("HC_SESSION"))
                        .resolve("files")
                        .resolve(terminal)
                val part = stage.resolve(".hc-put-$handle")
                val destination = stage.resolve("unfinished.bin")
                TerminalPutBeginRpc.putBegin(owner, 3u, "unfinished.bin", terminal, handle)
                TerminalPutChunkRpc.putChunk(owner, "YQ==", 0u, handle)
                assertContentEquals(byteArrayOf(97), Files.readAllBytes(part))
                assertFalse(Files.exists(destination))
                owner.close()
                withTimeout(10_000) {
                    while (Files.exists(part)) delay(20)
                }
                assertFalse(Files.exists(destination))
                val liveHandle = "eeeeeeeeeeeeeeee"
                TerminalPutBeginRpc.putBegin(survivor, 3u, "survivor.bin", terminal, liveHandle)
                TerminalPutChunkRpc.putChunk(survivor, "eHl6", 0u, liveHandle)
                val landed = TerminalPutFinishRpc.putFinish(survivor, liveHandle)
                assertEquals(stage.resolve("survivor.bin"), Path.of(landed.path))
                assertContentEquals("xyz".toByteArray(), Files.readAllBytes(Path.of(landed.path)))
            } finally {
                owner.close()
            }
        }
    }

    @Test
    fun chunkedMethodsRequireFramedMode() {
        withSession(false) { _, session, terminal ->
            val handle = "dddddddddddddddd"
            assertKind("needs_framed") { TerminalPutBeginRpc.putBegin(session, 1u, "x", terminal, handle) }
            assertKind("needs_framed") { TerminalPutChunkRpc.putChunk(session, "eA==", 0u, handle) }
            assertKind("needs_framed") { TerminalPutFinishRpc.putFinish(session, handle) }
            assertKind("needs_framed") { TerminalPutAbortRpc.putAbort(session, handle) }
        }
    }

    private fun withSession(
        framed: Boolean,
        block: suspend (PinnedCoreFixture, HerdrSession, String) -> Unit,
    ) {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(60_000) {
                    val session =
                        HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = framed)
                    try {
                        val terminal = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "60"))).address
                        block(core, session, terminal)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    private suspend fun assertKind(
        kind: String,
        block: suspend () -> Unit,
    ) {
        val error = assertFailsWith<RpcException> { block() }
        assertEquals(
            kind,
            error.data!!
                .jsonObject
                .getValue("kind")
                .jsonPrimitive.content,
        )
    }

    private fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
}
