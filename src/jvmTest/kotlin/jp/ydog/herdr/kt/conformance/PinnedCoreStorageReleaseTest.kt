package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.protocol.JsonLineLimits
import jp.ydog.herdr.kt.rpc.generated.DocGetResult
import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.DocSetResult
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.Edit
import jp.ydog.herdr.kt.rpc.generated.FileEditRpc
import jp.ydog.herdr.kt.rpc.generated.FileResult
import jp.ydog.herdr.kt.rpc.generated.FileWriteRpc
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.SessionLimits
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PinnedCoreStorageReleaseTest {
    @Test
    fun documentsRejectInvalidNamesAndOversizedValues() =
        withCore { session, _ ->
            for (name in listOf("", "bad/name", "t1")) {
                assertRpcError("invalid_params", -32602) { DocGetRpc.get(session, name) }
            }
            assertRpcError("invalid_params", -32602) {
                DocSetRpc.set(session, "app", JsonPrimitive("x".repeat(1024 * 1024)), 0u)
            }
            assertEquals(DocGetResult(JsonNull, 0u), DocGetRpc.get(session, "app"))
        }

    @Test
    fun documentVersionsAndConflictsPreserveValues() =
        withCore { session, _ ->
            val value = Json.parseToJsonElement("""{"terminal":"t1","nested":[1,true,null]}""")
            assertEquals(DocGetResult(JsonNull, 0u), DocGetRpc.get(session, "app"))
            assertEquals(DocSetResult(1u), DocSetRpc.set(session, "app", value, 0u))
            assertRpcError("conflict", -32000) { DocSetRpc.set(session, "app", JsonPrimitive("stale"), 0u) }
            assertEquals(DocGetResult(value, 1u), DocGetRpc.get(session, "app"))
            assertEquals(DocSetResult(2u), DocSetRpc.set(session, "app", JsonNull, 1u))
            assertEquals(DocGetResult(JsonNull, 2u), DocGetRpc.get(session, "app"))
        }

    @Test
    fun typedFileWritesAndEditsAreAtomicOnFailure() =
        withCore { session, core ->
            val cwd = OptionalNullable.Value(core.scratch.toString())
            val path = core.scratch.resolve("nested/file.txt")
            val original = "a b c\nd b e\n"
            val data = Base64.getEncoder().encodeToString(original.toByteArray())
            assertEquals(FileResult(path.toString(), 12u), FileWriteRpc.write(session, data, "nested/file.txt", cwd))
            assertEquals(original, Files.readString(path))
            assertEquals(
                FileResult(path.toString(), 12u),
                FileEditRpc.edit(session, listOf(Edit("a", "A"), Edit("e\n", "E\n")), "nested/file.txt", cwd),
            )
            val edited = "A b c\nd b E\n"
            assertEquals(edited, Files.readString(path))
            assertRpcError("edit_failed", -32000, "edit 2 is in the file 2 times") {
                FileEditRpc.edit(session, listOf(Edit("A", "a"), Edit(" b ", "")), "nested/file.txt", cwd)
            }
            assertEquals(edited, Files.readString(path))
            assertRpcError("edit_failed", -32000, "edits 1 and 2 overlap") {
                FileEditRpc.edit(session, listOf(Edit("A b", ""), Edit("b c", "")), "nested/file.txt", cwd)
            }
            assertEquals(edited, Files.readString(path))
            assertRpcError("invalid_params", -32602) {
                FileEditRpc.edit(session, listOf(Edit("", "x")), "nested/file.txt", cwd)
            }
            assertRpcError("invalid_params", -32602) { FileEditRpc.edit(session, emptyList(), "nested/file.txt", cwd) }
            assertEquals(edited, Files.readString(path))

            Files.writeString(path, original)
            assertEquals(
                FileResult(path.toString(), 10u),
                FileEditRpc.edit(session, listOf(Edit("a", "b"), Edit("b c", "x")), "nested/file.txt", cwd),
            )
            assertEquals("b x\nd b e\n", Files.readString(path))
            Files.writeString(path, "aaa")
            assertRpcError("edit_failed", -32000, "the old text is in the file 2 times") {
                FileEditRpc.edit(session, listOf(Edit("aa", "X")), "nested/file.txt", cwd)
            }
            assertEquals("aaa", Files.readString(path))
            Files.writeString(path, original)
            assertRpcError("edit_failed", -32000, "the old text is not in the file") {
                FileEditRpc.edit(session, listOf(Edit("z", "")), "nested/file.txt", cwd)
            }
            assertEquals(original, Files.readString(path))
        }

    private fun withCore(block: suspend (HerdrSession, PinnedCoreFixture) -> Unit) {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(60_000) {
                    val session =
                        HerdrSession.connect(
                            LocalProcessTransport.start(core.transportConfig()),
                            limits = SessionLimits(jsonLine = JsonLineLimits(maxLineBytes = 9 * 1024 * 1024)),
                        )
                    try {
                        block(session, core)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    private suspend fun assertRpcError(
        kind: String,
        code: Int,
        message: String? = null,
        block: suspend () -> Unit,
    ) {
        val error = assertFailsWith<RpcException> { block() }
        assertEquals(code, error.code)
        if (message != null) assertEquals(message, error.message)
        assertEquals(
            kind,
            error.data!!
                .jsonObject
                .getValue("kind")
                .jsonPrimitive.content,
        )
    }
}
