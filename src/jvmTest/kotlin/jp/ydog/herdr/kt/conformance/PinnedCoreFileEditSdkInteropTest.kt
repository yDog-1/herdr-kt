package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Edit
import jp.ydog.herdr.kt.rpc.generated.FileEditRpc
import jp.ydog.herdr.kt.rpc.generated.FileResult
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PinnedCoreFileEditSdkInteropTest {
    @Test
    fun editsReturnPathAndByteCount() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(60_000) {
                    val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                    try {
                        val path = core.scratch.resolve("success.txt")
                        Files.writeString(path, "alpha beta\n")
                        val result =
                            FileEditRpc.edit(session, listOf(Edit("beta", "猫"), Edit("alpha", "A")), path.toString())
                        assertEquals(FileResult(path.toString(), 6u), result)
                        assertContentEquals("A 猫\n".toByteArray(), Files.readAllBytes(path))
                    } finally {
                        session.close()
                    }
                }
            }
        }

    @Test
    fun invalidEditsLeaveOriginalBytesUntouched() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(60_000) {
                    val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                    try {
                        val cases =
                            listOf(
                                "a b c\nd b e\n" to listOf(Edit("a", "A"), Edit(" b ", "")),
                                "aaa" to listOf(Edit("aa", "X")),
                                "a b c" to listOf(Edit("a b", ""), Edit("b c", "")),
                                "a" to listOf(Edit("a", "b"), Edit("b", "c")),
                                "a" to listOf(Edit("z", "x")),
                            )
                        for ((index, case) in cases.withIndex()) {
                            val path = core.scratch.resolve("refused-$index.txt")
                            val original = case.first.toByteArray()
                            Files.write(path, original)
                            val error =
                                assertFailsWith<RpcException> {
                                    FileEditRpc.edit(session, case.second, path.toString())
                                }
                            assertEquals(-32000, error.code)
                            assertEquals(
                                "edit_failed",
                                error.data!!
                                    .jsonObject
                                    .getValue("kind")
                                    .jsonPrimitive.content,
                            )
                            assertContentEquals(original, Files.readAllBytes(path))
                        }
                    } finally {
                        session.close()
                    }
                }
            }
        }
}
