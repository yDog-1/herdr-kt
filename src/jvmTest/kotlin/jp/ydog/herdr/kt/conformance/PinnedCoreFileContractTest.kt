package jp.ydog.herdr.kt.conformance

import kotlinx.serialization.json.JsonObject
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Wire evidence for the pinned `file.read`, `file.write`, and `file.edit` contract.
 *
 * Covers `crates/herdr-core/tests/files.rs` and the `crates/herdr-core/src/files.rs` unit rows
 * through the public RPCs. The machine half of the first row needs a fake SSH target and stays
 * open; every row stays open until the same assertions run through the SDK modules.
 */
class PinnedCoreFileContractTest {
    private val source =
        (1..6000).joinToString("") { i ->
            """
            |fn f$i() -> u32 {
            |    $i
            |}
            |
            """.trimMargin()
        }

    /** `tests/files.rs::files_are_written_read_and_edited_here_and_on_a_machine`, here half. */
    @Test
    fun filesAreWrittenReadAndEditedThroughTheRpc() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val here = core.scratch.toString()
            val file = Path.of(here, "src/lib.rs")

            val written = call(conn, 1, "file.write", writeParams("src/lib.rs", here, source.toByteArray()))
            val result = written.objectValue("result")!!
            assertEquals(file.toString(), result.textValue("path"), "the reply names the absolute file: $written")
            assertEquals(source.toByteArray().size, result.intValue("bytes"))
            assertEquals(source, Files.readString(file), "the missing folder is made and the content kept")

            val whole = call(conn, 2, "file.read", readParams("src/lib.rs", here)).objectValue("result")!!
            assertEquals(source, whole.textValue("text"), "a read gives the file as it is")
            assertEquals(1, whole.intValue("first"))
            assertEquals(18_000, whole.intValue("last"))
            assertEquals(18_000, whole.intValue("lines"))

            val part =
                call(
                    conn,
                    3,
                    "file.read",
                    """{"path":"src/lib.rs","cwd":${jsonQuoted(here)},"offset":4,"limit":3}""",
                ).objectValue("result")!!
            val threeLines =
                """
                |fn f2() -> u32 {
                |    2
                |}
                |
                """.trimMargin()
            assertEquals(threeLines, part.textValue("text"), "an offset and limit give whole lines")
            assertEquals(4, part.intValue("first"))
            assertEquals(6, part.intValue("last"))
            assertEquals(18_000, part.intValue("lines"))

            val added =
                """
                |fn added() -> u32 {
                |    0
                |}
                |
                |fn f5000() -> u32 {
                """.trimMargin()
            val edited = source.replace("fn f5000() -> u32 {", added).replace("    7\n", "    70\n")
            val editReply =
                call(
                    conn,
                    4,
                    "file.edit",
                    editParams("src/lib.rs", here, listOf("fn f5000() -> u32 {" to added, "    7\n" to "    70\n")),
                ).objectValue("result")!!
            assertEquals(edited.toByteArray().size, editReply.intValue("bytes"))
            assertEquals(file.toString(), editReply.textValue("path"))
            assertEquals(edited, Files.readString(file), "both edits are made")

            val ambiguous =
                call(conn, 5, "file.edit", editParams("src/lib.rs", here, listOf("fn f1(" to "fn g1(", "u32" to "u64")))
            assertEquals(-32000, ambiguous.errorCode())
            assertEquals("edit_failed", ambiguous.errorKind(), "an ambiguous edit is refused: $ambiguous")
            assertTrue(ambiguous.errorMessage()!!.contains("6001 times"), "the refusal names the count: $ambiguous")
            assertEquals(edited, Files.readString(file), "all or none leaves the file untouched")
        }
    }

    /** `tests/files.rs::a_write_swaps_the_file_in_whole_and_keeps_what_it_was`. */
    @Test
    fun writeSwapsTheFileInWholeAndKeepsWhatItWas() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val dir = Files.createDirectories(core.scratch.resolve("w"))
            val script = dir.resolve("run.sh")
            Files.writeString(script, "old")
            Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-x---"))
            Files.createSymbolicLink(dir.resolve("link"), Path.of("run.sh"))
            val cwd = dir.toString()

            val throughLink =
                call(conn, 1, "file.write", writeParams("link", cwd, "#!/bin/sh\n".toByteArray()))
                    .objectValue("result")!!
            assertEquals(script.toString(), throughLink.textValue("path"), "the reply names the link's target")
            assertEquals(10, throughLink.intValue("bytes"))
            assertEquals("#!/bin/sh\n", Files.readString(script), "the target is written through the link")
            assertTrue(Files.isSymbolicLink(dir.resolve("link")), "the link stays a link")
            assertEquals(
                PosixFilePermissions.fromString("rwxr-x---"),
                Files.getPosixFilePermissions(script),
                "the old mode is kept",
            )
            assertEquals(
                listOf("link", "run.sh"),
                Files.list(dir).use { entries -> entries.map { it.fileName.toString() }.sorted().toList() },
                "no temp file is left behind",
            )

            Files.createSymbolicLink(dir.resolve("dangling"), Path.of("later.sh"))
            val dangling =
                call(conn, 2, "file.write", writeParams("dangling", cwd, "x".toByteArray())).objectValue("result")!!
            assertEquals(dir.resolve("later.sh").toString(), dangling.textValue("path"))
            assertEquals("x", Files.readString(dir.resolve("later.sh")), "a dangling link is made where it points")
            assertTrue(Files.isSymbolicLink(dir.resolve("dangling")))

            val missing = call(conn, 3, "file.read", readParams("nope", cwd))
            assertEquals(-32000, missing.errorCode())
            assertEquals("not_found", missing.errorKind())

            Files.write(dir.resolve("bin"), byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
            val notText = call(conn, 4, "file.read", readParams("bin", cwd))
            assertEquals(-32000, notText.errorCode())
            assertEquals("not_text", notText.errorKind())

            assertEquals(0, ProcessBuilder("mkfifo", dir.resolve("fifo").toString()).start().waitFor())
            val piped = call(conn, 5, "file.read", readParams("fifo", cwd))
            assertEquals(-32602, piped.errorCode(), "a pipe is refused before it could block: $piped")
            assertEquals("invalid_params", piped.errorKind())

            RandomAccessFile(dir.resolve("huge").toFile(), "rw").use { it.setLength(65L shl 20) }
            val tooLong = call(conn, 6, "file.read", readParams("huge", cwd))
            assertEquals(-32602, tooLong.errorCode(), "a file over 64 MB is refused: $tooLong")
            assertEquals("invalid_params", tooLong.errorKind())

            val refused = call(conn, 7, "file.write", writeParams("big", cwd, ByteArray((8 shl 20) + 1)))
            assertEquals(-32602, refused.errorCode(), "a write stops at 8 MB: $refused")
            assertEquals("invalid_params", refused.errorKind())

            val relative = call(conn, 8, "file.read", readParams("run.sh", "w")).objectValue("result")!!
            assertEquals("#!/bin/sh\n", relative.textValue("text"), "a relative cwd starts at the core's cwd")
        }
    }

    /** `src/files.rs::edits_each_match_once_in_the_original_and_never_overlap`, matching half. */
    @Test
    fun editRulesMatchOnceInTheOriginalAndNeverOverlap() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val here = core.scratch.toString()
            val original = "a b c\nd b e\n"
            var id = 0

            write(conn, ++id, "as-was.txt", here, original)
            val asWas =
                call(conn, ++id, "file.edit", editParams("as-was.txt", here, listOf("a" to "b", "b c" to "x")))
                    .objectValue("result")!!
            assertEquals(10, asWas.intValue("bytes"))
            assertEquals(
                "b x\nd b e\n",
                Files.readString(Path.of(here, "as-was.txt")),
                "two disjoint edits are both made; this case alone cannot tell original matching from sequential",
            )

            write(conn, ++id, "pinned-pair.txt", here, original)
            call(conn, ++id, "file.edit", editParams("pinned-pair.txt", here, listOf("a" to "A", "e\n" to "E\n")))
            assertEquals(
                """
                |A b c
                |d b E
                |
                """.trimMargin(),
                Files.readString(Path.of(here, "pinned-pair.txt")),
                "each edit replaces its own occurrence",
            )

            write(conn, ++id, "original.txt", here, "a")
            val originalMatch =
                call(conn, ++id, "file.edit", editParams("original.txt", here, listOf("a" to "b", "b" to "c")))
            assertEquals(
                -32000,
                originalMatch.errorCode(),
                "a later old is not found in an earlier edit's new text: $originalMatch",
            )
            assertEquals("edit_failed", originalMatch.errorKind())
            assertEquals("edit 2 is not in the file", originalMatch.errorMessage())
            assertEquals("a", Files.readString(Path.of(here, "original.txt")), "the file is untouched")
        }
    }

    /** `src/files.rs::edits_each_match_once_in_the_original_and_never_overlap`, refusal half. */
    @Test
    fun editRefusalsLeaveTheFileUntouched() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val here = core.scratch.toString()
            val original = "a b c\nd b e\n"
            var id = 0

            write(conn, ++id, "twice.txt", here, original)
            val twice = call(conn, ++id, "file.edit", editParams("twice.txt", here, listOf("a" to "A", " b " to "")))
            assertEquals(original, Files.readString(Path.of(here, "twice.txt")), "all or none")
            assertEquals(-32000, twice.errorCode())
            assertEquals("edit_failed", twice.errorKind())
            assertEquals("edit 2 is in the file 2 times", twice.errorMessage())

            write(conn, ++id, "overlap.txt", here, original)
            val overlap =
                call(conn, ++id, "file.edit", editParams("overlap.txt", here, listOf("a b" to "", "b c" to "")))
            assertEquals(-32000, overlap.errorCode())
            assertEquals("edit_failed", overlap.errorKind())
            assertEquals("edits 1 and 2 overlap", overlap.errorMessage())

            write(conn, ++id, "aaa.txt", here, "aaa")
            val overlappingCount = call(conn, ++id, "file.edit", editParams("aaa.txt", here, listOf("aa" to "X")))
            assertEquals(-32000, overlappingCount.errorCode())
            assertEquals("edit_failed", overlappingCount.errorKind())
            assertEquals(
                "the old text is in the file 2 times",
                overlappingCount.errorMessage(),
                "overlapping finds count",
            )

            val absent = call(conn, ++id, "file.edit", editParams("twice.txt", here, listOf("z" to "")))
            assertEquals(-32000, absent.errorCode())
            assertEquals("edit_failed", absent.errorKind())
            assertEquals("the old text is not in the file", absent.errorMessage())

            val emptyOld = call(conn, ++id, "file.edit", editParams("twice.txt", here, listOf("" to "x")))
            assertEquals(-32602, emptyOld.errorCode())
            assertEquals("invalid_params", emptyOld.errorKind())

            val noEdits = call(conn, ++id, "file.edit", """{"path":"twice.txt","cwd":${jsonQuoted(here)},"edits":[]}""")
            assertEquals(-32602, noEdits.errorCode())
            assertEquals("invalid_params", noEdits.errorKind())
        }
    }

    /** `src/files.rs::reads_give_whole_lines_from_an_offset_within_a_byte_cap`. */
    @Test
    fun readsGiveWholeLinesFromAnOffsetWithinTheByteCap() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val here = core.scratch.toString()

            write(
                conn,
                1,
                "four.txt",
                here,
                """
                |1
                |2
                |3
                |4
                """.trimMargin(),
            )
            val part =
                call(
                    conn,
                    2,
                    "file.read",
                    """{"path":"four.txt","cwd":${jsonQuoted(here)},"offset":2,"limit":2}""",
                ).objectValue("result")!!
            assertEquals("2\n3\n", part.textValue("text"))
            assertEquals(2, part.intValue("first"))
            assertEquals(3, part.intValue("last"))
            assertEquals(4, part.intValue("lines"))

            write(conn, 3, "empty.txt", here, "")
            val empty = call(conn, 4, "file.read", readParams("empty.txt", here)).objectValue("result")!!
            assertEquals("", empty.textValue("text"))
            assertEquals(1, empty.intValue("first"))
            assertEquals(0, empty.intValue("last"))
            assertEquals(0, empty.intValue("lines"))

            write(conn, 5, "one.txt", here, "1\n")
            val past =
                call(conn, 6, "file.read", """{"path":"one.txt","cwd":${jsonQuoted(here)},"offset":3}""")
            assertEquals(-32602, past.errorCode(), "an offset past the end is refused: $past")
            assertEquals("invalid_params", past.errorKind())
            assertTrue(past.errorMessage()!!.contains("the file has 1 lines"))

            exec(conn, 7, "yes ${"x".repeat(100)} | head -c 9000000 > many.txt")
            val many = call(conn, 8, "file.read", readParams("many.txt", here)).objectValue("result")!!
            val text = many.textValue("text")!!
            assertTrue(text.endsWith("\n"), "a capped read stops at a whole line")
            assertTrue(text.toByteArray().size <= (8 shl 20), "the capped text fits the 8 MB reply cap")
            assertTrue(
                many.intValue("last")!! < many.intValue("lines")!!,
                "the cap leaves later lines out: last=${many.intValue("last")} of ${many.intValue("lines")}",
            )

            exec(conn, 9, "head -c 9000000 /dev/zero | tr '\\0' 'a' > onebig.txt")
            val oneLine = call(conn, 10, "file.read", readParams("onebig.txt", here))
            assertEquals(-32602, oneLine.errorCode(), "one line over the cap is refused: $oneLine")
            assertEquals("invalid_params", oneLine.errorKind())
            assertTrue(oneLine.errorMessage()!!.contains("over 8 MB"))
        }
    }

    private fun call(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        method: String,
        params: String,
    ): JsonObject = conn.callJson(id, method, params)

    private fun write(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        path: String,
        cwd: String,
        text: String,
    ) = call(conn, id, "file.write", writeParams(path, cwd, text.toByteArray())).objectValue("result")!!

    private fun exec(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        line: String,
    ) {
        val reply = call(conn, id, "machine.exec", """{"argv":["sh","-c",${jsonQuoted(line)}]}""")
        assertEquals(0, reply.objectValue("result")!!.intValue("code"), "the setup command must succeed: $reply")
    }

    private fun readParams(
        path: String,
        cwd: String,
    ): String = """{"path":${jsonQuoted(path)},"cwd":${jsonQuoted(cwd)}}"""

    private fun writeParams(
        path: String,
        cwd: String,
        bytes: ByteArray,
    ): String = """{"path":${jsonQuoted(path)},"cwd":${jsonQuoted(cwd)},"data":${jsonQuoted(b64(bytes))}}"""

    private fun editParams(
        path: String,
        cwd: String,
        edits: List<Pair<String, String>>,
    ): String {
        val list = edits.joinToString(",") { (old, new) -> """{"old":${jsonQuoted(old)},"new":${jsonQuoted(new)}}""" }
        return """{"path":${jsonQuoted(path)},"cwd":${jsonQuoted(cwd)},"edits":[$list]}"""
    }

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun JsonObject.errorMessage(): String? = objectValue("error")?.textValue("message")
}
