package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalPutRpc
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
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
