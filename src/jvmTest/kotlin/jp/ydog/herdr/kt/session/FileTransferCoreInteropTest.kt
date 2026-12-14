package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.rpc.generated.Edit
import jp.ydog.herdr.kt.rpc.generated.FileEditRpc
import jp.ydog.herdr.kt.rpc.generated.FileReadRpc
import jp.ydog.herdr.kt.rpc.generated.FileWriteRpc
import jp.ydog.herdr.kt.rpc.generated.MachineExecRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutAbortRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutBeginRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutChunkRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutFinishRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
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

/** A fresh folder under the isolated HOME, for path-restriction fixtures. */
private fun scratchDirectory(): File = File(scratchPath("scratch")).parentFile.also { check(it.isDirectory) }

/** Runs [script] in Core's own shell, with [args] as `$1`.., and returns its standard output. */
private suspend fun shell(
    session: HerdrSession,
    script: String,
    vararg args: String,
): String {
    val executed =
        MachineExecRpc.exec(
            session,
            argv = Optional.Value(listOf("sh", "-c", script, "sh") + args.toList()),
        )
    assertEquals(
        OptionalNullable.Value(0),
        executed.code,
        "`$script` failed: ${Base64.getDecoder().decode(executed.stderr).decodeToString()}",
    )
    return Base64.getDecoder().decode(executed.stdout).decodeToString()
}

/** Every part file the pinned Core keeps for an unfinished put, seen through its own `find`. */
private suspend fun hiddenPutParts(session: HerdrSession): List<String> =
    shell(session, "find \"\$XDG_STATE_HOME\" -name '.hc-put-*' -print")
        .lines()
        .filter { it.isNotBlank() }

/** Waits, within [timeoutMillis], until [condition] holds; a bounded wait, never a fixed sleep. */
private suspend fun awaitWithin(
    what: String,
    timeoutMillis: Long = 10_000,
    condition: suspend () -> Boolean,
) {
    val deadline = System.nanoTime() + timeoutMillis * 1_000_000
    while (!condition()) {
        check(System.nanoTime() < deadline) { "waited ${timeoutMillis}ms until $what" }
        delay(20)
    }
}

/** A transport that slows every read, so a caller has time to walk away mid-upload while Core works. */
private class DelayedReads(
    private val delegate: ByteStreamTransport,
    private val readDelayMillis: Long,
) : ByteStreamTransport {
    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        delay(readDelayMillis)
        return delegate.read(destination, offset, length)
    }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int = delegate.write(source, offset, length)

    override fun close() {
        delegate.close()
    }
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

    @Test
    fun anAbortedPutRemovesItsPartAndFreesItsHandle(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            try {
                withLiveTerminal(session) { terminal ->
                    val handle = "0123456789abcdef"
                    TerminalPutBeginRpc.putBegin(
                        session,
                        bytes = 2_097_152uL,
                        name = "aborted.bin",
                        terminal = terminal,
                        transfer = handle,
                    )
                    TerminalPutChunkRpc.putChunk(
                        session,
                        data = Base64.getEncoder().encodeToString(patterned(1_048_576)),
                        offset = 0uL,
                        transfer = handle,
                    )
                    assertEquals(1, hiddenPutParts(session).size, "a begun put keeps its part")
                    val badHandle =
                        assertFailsWith<RpcException> {
                            TerminalPutAbortRpc.putAbort(session, transfer = "not-hex-at-all")
                        }
                    assertEquals("invalid_params", errorKind(badHandle), badHandle.message)
                    TerminalPutAbortRpc.putAbort(session, transfer = handle)
                    awaitWithin("the aborted part is removed") { hiddenPutParts(session).isEmpty() }
                    val pieceAfterAbort =
                        assertFailsWith<RpcException> {
                            TerminalPutChunkRpc.putChunk(
                                session,
                                data = Base64.getEncoder().encodeToString(byteArrayOf(1)),
                                offset = 0uL,
                                transfer = handle,
                            )
                        }
                    assertEquals("not_found", errorKind(pieceAfterAbort), pieceAfterAbort.message)
                    val begunAgain =
                        TerminalPutBeginRpc.putBegin(
                            session,
                            bytes = 1uL,
                            name = "again.bin",
                            terminal = terminal,
                            transfer = handle,
                        )
                    assertEquals(handle, begunAgain.transfer, "the abort left nothing holding the handle")
                    TerminalPutAbortRpc.putAbort(session, transfer = handle)
                    TerminalPutAbortRpc.putAbort(session, transfer = "ffffffffffffffff")
                }
            } finally {
                session.close()
            }
        }

    @Test
    fun aCancelledPutAbortsItsPartAndKeepsTheConnection(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = HerdrSession.connect(DelayedReads(PinnedCoreAttach.transport(), 200), framed = true)
            try {
                withLiveTerminal(session) { terminal ->
                    val upload =
                        launch(Dispatchers.Default) {
                            session.putFile(
                                terminal = terminal,
                                name = "cancelled.bin",
                                bytes = patterned(MAX_TRANSFER_BYTES),
                                transfer = "abcdef0123456789",
                            )
                        }
                    awaitWithin("the upload began a part") { hiddenPutParts(session).isNotEmpty() }
                    upload.cancel()
                    upload.join()
                    assertTrue(upload.isCancelled, "the caller's cancellation reached the upload")
                    awaitWithin("the cancelled upload removed its part") { hiddenPutParts(session).isEmpty() }
                    val landed = session.putFile(terminal = terminal, name = "after.bin", bytes = byteArrayOf(1, 2, 3))
                    assertEquals(3uL, landed.bytes)
                    assertEquals(sha256(byteArrayOf(1, 2, 3)), sha256OfFile(session, landed.path))
                }
            } finally {
                session.close()
            }
        }

    @Test
    fun aPutThatMeetsAFinishedTerminalLeavesNoPart(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = HerdrSession.connect(DelayedReads(PinnedCoreAttach.transport(), 250), framed = true)
            var terminal: String? = null
            try {
                val live = PinnedCoreAttach.run(session, "sleep 30")
                terminal = live
                val upload =
                    async(Dispatchers.Default) {
                        runCatching {
                            session.putFile(
                                terminal = live,
                                name = "orphaned.bin",
                                bytes = patterned(MAX_TRANSFER_BYTES),
                                transfer = "1111222233334444",
                            )
                        }.exceptionOrNull()
                    }
                awaitWithin("the upload began a part") { hiddenPutParts(session).isNotEmpty() }
                TerminalKillRpc.kill(session, terminal = live)
                val failure = assertIs<RpcException>(upload.await(), "a put whose terminal went fails at the boundary")
                assertTrue(
                    errorKind(failure) in setOf("finished", "not_found"),
                    "a put whose terminal went fails as finished or not_found, not ${errorKind(failure)}",
                )
                awaitWithin("the orphaned part is removed") { hiddenPutParts(session).isEmpty() }
            } finally {
                terminal?.let { gone ->
                    runCatching { TerminalKillRpc.kill(session, terminal = gone) }
                    runCatching { TerminalRmRpc.rm(session, terminal = gone) }
                }
                session.close()
            }
        }

    @Test
    fun aClosedConnectionRemovesItsPart(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            try {
                withLiveTerminal(session) { terminal ->
                    val handle = "deadbeefdeadbeef"
                    val dropping = HerdrSession.connect(PinnedCoreAttach.transport(), framed = true)
                    try {
                        TerminalPutBeginRpc.putBegin(
                            dropping,
                            bytes = 2_097_152uL,
                            name = "dropped.bin",
                            terminal = terminal,
                            transfer = handle,
                        )
                        TerminalPutChunkRpc.putChunk(
                            dropping,
                            data = Base64.getEncoder().encodeToString(patterned(1_048_576)),
                            offset = 0uL,
                            transfer = handle,
                        )
                        assertEquals(1, hiddenPutParts(session).size)
                    } finally {
                        dropping.close()
                    }
                    awaitWithin("the part goes with its connection") { hiddenPutParts(session).isEmpty() }
                    val begunAgain =
                        TerminalPutBeginRpc.putBegin(
                            session,
                            bytes = 1uL,
                            name = "again.bin",
                            terminal = terminal,
                            transfer = handle,
                        )
                    assertEquals(handle, begunAgain.transfer, "the closed connection left nothing holding the handle")
                    TerminalPutAbortRpc.putAbort(session, transfer = handle)
                }
            } finally {
                session.close()
            }
        }

    @Test
    fun aPutNameStaysBesideItsTerminal(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            try {
                withLiveTerminal(session) { terminal ->
                    assertPutNamesLandBesideTheTerminal(session, terminal)
                }
            } finally {
                session.close()
            }
        }

    @Test
    fun filePathsFollowCwdAndAbsolutePaths(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            try {
                assertCwdAndAbsolutePaths(session, scratchDirectory())
            } finally {
                session.close()
            }
        }

    @Test
    fun fileReadsRefuseWhatCouldBlockOrNeverEnd(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            try {
                assertReadRefusals(session, scratchDirectory())
            } finally {
                session.close()
            }
        }

    @Test
    fun aWriteSwapsTheFileInWholeAndKeepsWhatItWas(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            try {
                assertWriteSwapsIn(session, scratchDirectory())
            } finally {
                session.close()
            }
        }

    @Test
    fun transferredBytesAreNeverExecuted(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            val marker = scratchPath("ran")
            var started: String? = null
            try {
                withLiveTerminal(session) { terminal ->
                    val body =
                        """
                        #!/bin/sh
                        touch "$marker"
                        """.trimIndent().encodeToByteArray()
                    session.writeFile(path = File(scratchDirectory(), "written.sh").path, bytes = body)
                    session.putFile(terminal = terminal, name = "put.sh", bytes = body)
                    // A bounded settle: a transfer that ran its bytes would have made the marker by now.
                    delay(500)
                    assertFalse(File(marker).exists(), "a write or put executed the bytes it carried")
                    assertEquals("absent", shell(session, "test -e \"\$1\" || printf absent", marker))
                    started =
                        TerminalRunRpc
                            .run(
                                session,
                                argv = Optional.Value(listOf("sh", "-c", "touch \"\$1\"", "sh", marker)),
                            ).address
                    awaitWithin("the deliberate run made the marker") { File(marker).exists() }
                    val both =
                        assertFailsWith<RpcException> {
                            TerminalRunRpc.run(
                                session,
                                argv = Optional.Value(listOf("true")),
                                line = OptionalNullable.Value("true"),
                            )
                        }
                    assertEquals("invalid_params", errorKind(both), "a run takes argv or a shell line, never both")
                }
            } finally {
                started?.let { gone ->
                    runCatching { TerminalKillRpc.kill(session, terminal = gone) }
                    runCatching { TerminalRmRpc.rm(session, terminal = gone) }
                }
                session.close()
            }
        }
}

/** A put lands beside its terminal under a kept name, whatever the name says, and goes with it. */
private suspend fun assertPutNamesLandBesideTheTerminal(
    session: HerdrSession,
    terminal: String,
) {
    val travelled = session.putFile(terminal = terminal, name = "../../escape.bin", bytes = byteArrayOf(7))
    assertTrue(travelled.path.contains("/files/"), "a put lands in the terminal's folder: ${travelled.path}")
    assertTrue(travelled.path.endsWith("/escape.bin"), travelled.path)
    assertEquals(sha256(byteArrayOf(7)), sha256OfFile(session, travelled.path))
    val stateHome = requireNotNull(System.getenv("XDG_STATE_HOME")) { "the runner sets XDG_STATE_HOME" }
    val found =
        shell(session, "find \"\$1\" -name escape.bin -print", stateHome)
            .lines()
            .filter { it.isNotBlank() }
    assertEquals(listOf(travelled.path), found, "nothing landed outside the terminal's folder")
    val elsewhere = File("/tmp", "elsewhere-${UUID.randomUUID()}.bin")
    val absolute = session.putFile(terminal = terminal, name = elsewhere.path, bytes = byteArrayOf(9))
    assertTrue(absolute.path.contains("/files/"), "an absolute name is reduced to its basename: ${absolute.path}")
    assertFalse(elsewhere.exists(), "a put never writes at the name it was given")
    val first = session.putFile(terminal = terminal, name = "shot.png", bytes = "one".encodeToByteArray())
    val second = session.putFile(terminal = terminal, name = "shot.png", bytes = "two".encodeToByteArray())
    assertTrue(second.path.endsWith("/shot-2.png"), "a taken name is kept with a suffix: ${second.path}")
    assertEquals("one", File(first.path).readText())
    assertEquals("two", File(second.path).readText())
    TerminalKillRpc.kill(session, terminal = terminal)
    TerminalRmRpc.rm(session, terminal = terminal)
    awaitWithin("the terminal's files go with it") { !File(first.path).exists() && !File(travelled.path).exists() }
}

/** A relative path starts at `cwd`, and an absolute one is taken as it is, whatever `cwd` says. */
private suspend fun assertCwdAndAbsolutePaths(
    session: HerdrSession,
    directory: File,
) {
    val written =
        session.writeFile(
            path = "sub/notes.txt",
            bytes = NOTES.encodeToByteArray(),
            cwd = OptionalNullable.Value(directory.path),
        )
    val expected = File(directory, "sub/notes.txt")
    assertEquals(expected.path, written.path, "a relative path lands under cwd")
    assertEquals(NOTES, expected.readText())
    val read = FileReadRpc.read(session, path = "sub/notes.txt", cwd = OptionalNullable.Value(directory.path))
    assertEquals(NOTES, read.text)
    val edited =
        FileEditRpc.edit(
            session,
            edits = listOf(Edit(old = "two", new = "2")),
            path = "sub/notes.txt",
            cwd = OptionalNullable.Value(directory.path),
        )
    assertEquals(expected.path, edited.path)
    assertEquals("one\n2\n", expected.readText())
    val absolute = File(directory, "abs.txt")
    val absoluteWritten =
        session.writeFile(
            path = absolute.path,
            bytes = "abs\n".encodeToByteArray(),
            cwd = OptionalNullable.Value("/nonexistent-elsewhere"),
        )
    assertEquals(absolute.path, absoluteWritten.path, "an absolute path is taken as is")
    assertEquals("abs\n", absolute.readText())
}

/** A read refuses what is missing, what could block, what is over its bound, and what is not text. */
private suspend fun assertReadRefusals(
    session: HerdrSession,
    directory: File,
) {
    val missing =
        assertFailsWith<RpcException> {
            FileReadRpc.read(session, path = "nope.txt", cwd = OptionalNullable.Value(directory.path))
        }
    assertEquals("not_found", errorKind(missing), missing.message)
    val fifo = File(directory, "fifo")
    shell(session, "mkfifo \"\$1\"", fifo.path)
    val fifoRead = assertFailsWith<RpcException> { FileReadRpc.read(session, path = fifo.path) }
    assertEquals("invalid_params", errorKind(fifoRead), "a pipe could block forever")
    val huge = File(directory, "huge")
    assertTrue(huge.createNewFile())
    java.io.RandomAccessFile(huge, "rw").use { it.setLength(65L shl 20) }
    val hugeRead = assertFailsWith<RpcException> { FileReadRpc.read(session, path = huge.path) }
    assertEquals("invalid_params", errorKind(hugeRead), "a file past read's bound is refused")
    val binary = File(directory, "binary")
    session.writeFile(path = binary.path, bytes = byteArrayOf(-1, -2))
    val binaryRead = assertFailsWith<RpcException> { FileReadRpc.read(session, path = binary.path) }
    assertEquals("not_text", errorKind(binaryRead), "bytes that are not UTF-8 are not text")
}

/** A write is swapped in whole through a link, keeps the old mode, and leaves no temporary file. */
private suspend fun assertWriteSwapsIn(
    session: HerdrSession,
    directory: File,
) {
    val script = File(directory, "run.sh")
    script.writeText("old")
    Files.setPosixFilePermissions(script.toPath(), PosixFilePermissions.fromString("rwxr-x---"))
    val link = File(directory, "link")
    Files.createSymbolicLink(link.toPath(), Paths.get("run.sh"))
    session.writeFile(path = link.path, bytes = "#!/bin/sh\n".encodeToByteArray())
    assertEquals("#!/bin/sh\n", script.readText(), "a write follows the link to its target")
    assertTrue(Files.isSymbolicLink(link.toPath()), "the link stays a link")
    assertEquals(
        "rwxr-x---",
        PosixFilePermissions.toString(Files.getPosixFilePermissions(script.toPath())),
        "an existing file keeps its mode",
    )
    val dangling = File(directory, "dangling")
    Files.createSymbolicLink(dangling.toPath(), Paths.get("later.sh"))
    session.writeFile(path = dangling.path, bytes = "x".encodeToByteArray())
    assertEquals("x", File(directory, "later.sh").readText(), "a dangling link is made where it points")
    assertTrue(Files.isSymbolicLink(dangling.toPath()))
    val staged = directory.listFiles().orEmpty().filter { it.name.startsWith(".") }
    assertTrue(staged.isEmpty(), "a write leaves no temporary file: $staged")
}

private const val NOTES: String = "one\ntwo\n"
