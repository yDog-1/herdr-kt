package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.FileResult
import jp.ydog.herdr.kt.rpc.generated.FileWriteRpc
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PinnedCoreFileWriteOutcomesTest {
    @Test
    fun writeReturnsAbsolutePathAndDecodedByteCountOnCreateAndReplace() =
        withWriteSession { workspace, session ->
            val cwd = Files.createDirectory(workspace.resolve("project"))
            val relative = "nested/assets/bytes.bin"
            val target = cwd.resolve(relative)
            assertEquals(
                FileResult(target.toString(), 3u),
                FileWriteRpc.write(session, "AAH/", relative, cwd = OptionalNullable.Value(cwd.toString())),
            )
            assertContentEquals(byteArrayOf(0, 1, -1), Files.readAllBytes(target))

            val otherCwd = OptionalNullable.Value(workspace.toString())
            assertEquals(
                FileResult(target.toString(), 1u),
                FileWriteRpc.write(session, "/g==", target.toString(), cwd = otherCwd),
            )
            assertContentEquals(byteArrayOf(-2), Files.readAllBytes(target))
        }

    @Test
    fun writeReportsIoWhenAnAncestorIsAFileAndPreservesIt() =
        withWriteSession { workspace, session ->
            val original = byteArrayOf(7, 0, -1)
            val blocker = Files.write(workspace.resolve("blocker"), original)

            val error =
                assertFailsWith<RpcException> {
                    FileWriteRpc.write(session, "YQ==", blocker.resolve("nested/bytes.bin").toString())
                }
            assertEquals(-32000, error.code)
            assertEquals(JsonPrimitive("io"), error.data?.jsonObject?.get("kind"))
            assertContentEquals(original, Files.readAllBytes(blocker))
        }

    @Test
    fun writeReportsIoForNonemptyDirectoryAndPreservesItsContents() =
        withWriteSession { workspace, session ->
            val target = Files.createDirectory(workspace.resolve("assets"))
            val original = byteArrayOf(7, 0, -1)
            val existing = Files.write(target.resolve("keep.bin"), original)

            val error =
                assertFailsWith<RpcException> {
                    FileWriteRpc.write(session, "YQ==", target.toString())
                }
            assertEquals(-32000, error.code)
            assertEquals(JsonPrimitive("io"), error.data?.jsonObject?.get("kind"))
            assertContentEquals(original, Files.readAllBytes(existing))
            assertEquals(listOf(existing), Files.list(target).use { it.toList() })
            assertEquals(listOf(target), Files.list(workspace).use { it.toList() })
        }

    private fun withWriteSession(block: suspend (Path, HerdrSession) -> Unit) {
        PinnedCoreFixture.start().use { core ->
            val workspace = Files.createDirectory(core.scratch.toRealPath().resolve("file-write"))
            runBlocking {
                withTimeout(20_000) {
                    val session = HerdrSession.connect(core.connectTransport(), framed = false)
                    try {
                        block(workspace, session)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }
}
