package dev.herdr.sdk.session

import dev.herdr.sdk.rpc.generated.FileReadRpc
import dev.herdr.sdk.rpc.generated.FileWriteRpc
import dev.herdr.sdk.rpc.generated.MachineExecRpc
import dev.herdr.sdk.rpc.generated.Optional
import dev.herdr.sdk.rpc.generated.OptionalNullable
import dev.herdr.sdk.rpc.generated.TerminalKillRpc
import dev.herdr.sdk.rpc.generated.TerminalPutBeginRpc
import dev.herdr.sdk.rpc.generated.TerminalPutChunkRpc
import dev.herdr.sdk.rpc.generated.TerminalPutFinishRpc
import dev.herdr.sdk.rpc.generated.TerminalRmRpc
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private fun patterned(size: Int): ByteArray = ByteArray(size) { index -> ((index * 31 + 7) and 0xFF).toByte() }

private const val LINE_FEED: Char = '\n'

private val THREE_LINES: String = "one${LINE_FEED}two${LINE_FEED}three${LINE_FEED}"

private fun sha256(bytes: ByteArray): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { byte -> "%02x".format(byte) }

private fun errorKind(failure: RpcException): String? =
    failure.data
        ?.jsonObject
        ?.get("kind")
        ?.jsonPrimitive
        ?.content

/** The SHA-256 of the file at [path], read by the pinned Core's own `machine.exec` (`sha256sum`). */
private suspend fun sha256OfFile(
    session: HerdrSession,
    path: String,
): String {
    val executed =
        MachineExecRpc.exec(
            session,
            argv = Optional.Value(listOf("sha256sum", path)),
        )
    assertEquals(OptionalNullable.Value(0), executed.code, "sha256sum failed: ${executed.stderr}")
    return "${
        Base64.getDecoder().decode(executed.stdout).decodeToString().trim().substringBefore(" ")
    }"
}

private fun scratchPath(name: String): String {
    val home = requireNotNull(System.getenv("HOME")) { "the isolated runner sets HOME" }
    val directory = File(home, "herdr-kt-transfer-${UUID.randomUUID()}").apply { mkdirs() }
    return File(directory, name).path
}

private suspend fun <T> withLiveTerminal(
    session: HerdrSession,
    block: suspend (String) -> T,
): T {
    var address: String? = null
    try {
        address = PinnedCoreAttach.run(session, "sleep 30")
        return block(address)
    } finally {
        address?.let { live ->
            runCatching { TerminalKillRpc.kill(session, terminal = live) }
            runCatching { TerminalRmRpc.rm(session, terminal = live) }
        }
    }
}

/**
 * TRANSFER-01 against the pinned official Core: the chunked put lands binary bytes whole at the 8 MiB
 * boundary, Core refuses every pinned size violation, and the `file.read`/`file.write` window and
 * boundary results match the contract.
 */
class FileTransferCoreInteropTest {
    @Test
    fun chunkedPutLandsBinaryBytesWholeAndCompletes(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            try {
                withLiveTerminal(session) { terminal ->
                    val payload = patterned(2_621_440)
                    val result = session.putFile(terminal = terminal, name = "chunked.bin", bytes = payload)
                    assertEquals(payload.size.toULong(), result.bytes)
                    assertTrue(result.path.endsWith("chunked.bin"), "unexpected path ${result.path}")
                    assertEquals(sha256(payload), sha256OfFile(session, result.path))
                    val empty = session.putFile(terminal = terminal, name = "empty.bin", bytes = ByteArray(0))
                    assertEquals(0uL, empty.bytes)
                    assertEquals(sha256(ByteArray(0)), sha256OfFile(session, empty.path))
                }
            } finally {
                session.close()
            }
        }

    @Test
    fun putAtTheEightMebibyteBoundaryLandsWhole(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            try {
                withLiveTerminal(session) { terminal ->
                    val payload = patterned(8_388_608)
                    val result = session.putFile(terminal = terminal, name = "boundary.bin", bytes = payload)
                    assertEquals(8_388_608uL, result.bytes)
                    assertEquals(sha256(payload), sha256OfFile(session, result.path))
                }
            } finally {
                session.close()
            }
        }

    @Test
    fun coreRefusesAnOverSizeBeginAnOverSizePieceAndAPartialFinish(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            try {
                val handle = "0123456789abcdef"
                val tooBig =
                    assertFailsWith<RpcException> {
                        TerminalPutBeginRpc.putBegin(
                            session,
                            bytes = 8_388_609uL,
                            name = "too-big.bin",
                            terminal = "t1",
                            transfer = handle,
                        )
                    }
                assertEquals("invalid_params", errorKind(tooBig))
                withLiveTerminal(session) { terminal ->
                    TerminalPutBeginRpc.putBegin(
                        session,
                        bytes = 2_097_152uL,
                        name = "partial.bin",
                        terminal = terminal,
                        transfer = handle,
                    )
                    val overSizePiece =
                        assertFailsWith<RpcException> {
                            TerminalPutChunkRpc.putChunk(
                                session,
                                data = Base64.getEncoder().encodeToString(patterned(1_048_577)),
                                offset = 0uL,
                                transfer = handle,
                            )
                        }
                    assertEquals("invalid_params", errorKind(overSizePiece))
                    val partialFinish =
                        assertFailsWith<RpcException> {
                            TerminalPutFinishRpc.putFinish(session, transfer = handle)
                        }
                    assertEquals("invalid_params", errorKind(partialFinish), partialFinish.message)
                }
            } finally {
                session.close()
            }
        }

    @Test
    fun plainModeRefusesTheChunkedUpload(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect(framed = false)
            try {
                val failure =
                    assertFailsWith<RpcException> {
                        TerminalPutBeginRpc.putBegin(
                            session,
                            bytes = 1uL,
                            name = "plain.bin",
                            terminal = "t1",
                            transfer = "0123456789abcdef",
                        )
                    }
                assertEquals("needs_framed", errorKind(failure), failure.message)
            } finally {
                session.close()
            }
        }

    @Test
    fun fileReadGivesAWindowAndNonePastTheEnd(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            val path = scratchPath("lines.txt")
            try {
                session.writeFile(path = path, bytes = THREE_LINES.encodeToByteArray())
                val whole = FileReadRpc.read(session, path = path)
                assertEquals(THREE_LINES, whole.text)
                assertEquals(1uL, whole.first)
                assertEquals(3uL, whole.last)
                assertEquals(3uL, whole.lines)
                val window =
                    FileReadRpc.read(
                        session,
                        path = path,
                        limit = OptionalNullable.Value(1uL),
                        offset = OptionalNullable.Value(2uL),
                    )
                assertEquals("two\n", window.text)
                assertEquals(2uL, window.first)
                assertEquals(2uL, window.last)
                assertEquals(3uL, window.lines)
                val none =
                    FileReadRpc.read(
                        session,
                        path = path,
                        limit = OptionalNullable.Value(0uL),
                        offset = OptionalNullable.Value(2uL),
                    )
                assertEquals("", none.text)
                assertEquals(2uL, none.first)
                assertTrue(none.last < none.first, "an empty window has last < first")
                assertEquals(3uL, none.lines)
                val pastEnd =
                    assertFailsWith<RpcException> {
                        FileReadRpc.read(session, path = path, offset = OptionalNullable.Value(4uL))
                    }
                assertEquals("invalid_params", errorKind(pastEnd), pastEnd.message)
                val empty = scratchPath("empty.txt")
                session.writeFile(path = empty, bytes = ByteArray(0))
                val emptyRead = FileReadRpc.read(session, path = empty)
                assertEquals("", emptyRead.text)
                assertEquals(1uL, emptyRead.first)
                assertEquals(0uL, emptyRead.last, "an empty file has last < first")
                assertEquals(0uL, emptyRead.lines)
            } finally {
                session.close()
            }
        }

    @Test
    fun fileWriteAcceptsTheEightMebibyteBoundaryAndCoreRefusesOneByteMore(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            try {
                val payload = patterned(8_388_608)
                val path = scratchPath("boundary.bin")
                val written = session.writeFile(path = path, bytes = payload)
                assertEquals(8_388_608uL, written.bytes)
                assertEquals(path, written.path)
                assertEquals(sha256(payload), sha256OfFile(session, path))
                val refusedPath = scratchPath("too-big.bin")
                assertFailsWith<FileTransferException> {
                    session.writeFile(path = refusedPath, bytes = ByteArray(8_388_609))
                }
                assertFalse(File(refusedPath).exists(), "a locally refused write left a file")
                val coreRefusal =
                    assertFailsWith<RpcException> {
                        FileWriteRpc.write(
                            session,
                            data = Base64.getEncoder().encodeToString(ByteArray(8_388_609)),
                            path = refusedPath,
                        )
                    }
                assertEquals("invalid_params", errorKind(coreRefusal), coreRefusal.message)
                assertFalse(File(refusedPath).exists(), "Core refused the write but a file exists")
            } finally {
                session.close()
            }
        }
}
