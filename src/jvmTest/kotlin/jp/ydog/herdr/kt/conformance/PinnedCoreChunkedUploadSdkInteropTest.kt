package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalPutAbortRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutBeginRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutChunkRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutFinishRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class PinnedCoreChunkedUploadSdkInteropTest {
    @Test
    fun chunksFinishAsAFile() =
        withCoreSession { session, terminal, stage ->
            val begin = TerminalPutBeginRpc.putBegin(session, 3u, "finished.bin", terminal, HANDLE)
            assertEquals(HANDLE, begin.transfer)
            assertEquals(2uL, TerminalPutChunkRpc.putChunk(session, "AP8=", 0u, HANDLE).bytes)
            assertEquals(3uL, TerminalPutChunkRpc.putChunk(session, "Kg==", 2u, HANDLE).bytes)
            assertFalse(Files.exists(stage.resolve("finished.bin")))
            val result = TerminalPutFinishRpc.putFinish(session, HANDLE)
            assertEquals(3uL, result.bytes)
            assertEquals(stage.resolve("finished.bin"), Path.of(result.path))
            assertContentEquals(byteArrayOf(0, -1, 42), Files.readAllBytes(Path.of(result.path)))
        }

    @Test
    fun abortDiscardsPendingUpload() =
        withCoreSession { session, terminal, stage ->
            TerminalPutBeginRpc.putBegin(session, 2u, "discard.bin", terminal, HANDLE)
            TerminalPutChunkRpc.putChunk(session, "eA==", 0u, HANDLE)
            TerminalPutAbortRpc.putAbort(session, HANDLE)
            assertFalse(Files.exists(stage.resolve("discard.bin")))
            assertFalse(Files.exists(stage.resolve(".hc-put-$HANDLE")))
            val failure = assertFailsWith<RpcException> { TerminalPutFinishRpc.putFinish(session, HANDLE) }
            val kind =
                failure.data!!
                    .jsonObject["kind"]!!
                    .jsonPrimitive.content
            assertEquals("not_found", kind)
            assertEquals(HANDLE, TerminalPutBeginRpc.putBegin(session, 0u, "reused.bin", terminal, HANDLE).transfer)
            TerminalPutAbortRpc.putAbort(session, HANDLE)
        }

    private fun withCoreSession(test: suspend (HerdrSession, String, Path) -> Unit) {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(15_000) {
                    val session =
                        HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                    try {
                        val terminal = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "60"))).address
                        val stage =
                            core.scratch
                                .resolve("state/herdr-core")
                                .resolve(core.transportConfig().environment.getValue("HC_SESSION"))
                                .resolve("files")
                                .resolve(terminal)
                        test(session, terminal, stage)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    private companion object {
        const val HANDLE = "0123456789abcdef"
    }
}
