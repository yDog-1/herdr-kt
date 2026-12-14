package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.protocol.JsonLineLimits
import jp.ydog.herdr.kt.rpc.generated.FileReadResult
import jp.ydog.herdr.kt.rpc.generated.FileReadRpc
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.SessionLimits
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PinnedCoreTypedFileReadParityTest {
    // Core d21484342, crates/herdr-core/src/files.rs::reads_give_whole_lines_from_an_offset_within_a_byte_cap.
    @Test
    fun escapedControlLineAfterShortLineIsCutAtTheRealCap() =
        withCore { core, session ->
            val path = core.scratch.resolve("escaped.txt")
            val controlLine = "\u0001".repeat(1_398_100) + "\n"
            Files.writeString(path, "1\n" + controlLine)
            assertEquals(FileReadResult("1\n", 1u, 1u, 2u), FileReadRpc.read(session, path.toString()))
            assertEquals(
                FileReadResult(controlLine, 2u, 2u, 2u),
                FileReadRpc.read(session, path.toString(), offset = OptionalNullable.Value(2u)),
            )
        }

    @Test
    fun nullableAndRangeParametersUseCoreDefaults() =
        withCore { core, session ->
            val path = core.scratch.resolve("lines.txt")
            Files.writeString(path, "one\ntwo\nthree")
            assertEquals(
                FileReadResult("one\ntwo\nthree", 1u, 3u, 3u),
                FileReadRpc.read(
                    session,
                    "lines.txt",
                    cwd = OptionalNullable.Value(core.scratch.toString()),
                    limit = OptionalNullable.Null,
                    offset = OptionalNullable.Null,
                    on = OptionalNullable.Null,
                ),
            )
            assertEquals(
                FileReadResult("", 2u, 1u, 3u),
                FileReadRpc.read(
                    session,
                    path.toString(),
                    limit = OptionalNullable.Value(0u),
                    offset = OptionalNullable.Value(2u),
                ),
            )
        }

    @Test
    fun typedErrorsPreserveMissingInvalidTextAndNonFileKinds() =
        withCore { core, session ->
            val binary = core.scratch.resolve("binary")
            Files.write(binary, byteArrayOf(0xff.toByte(), 0xfe.toByte()))
            for ((path, kind) in listOf(
                core.scratch.resolve("missing") to "not_found",
                binary to "not_text",
                core.scratch to "invalid_params",
            )) {
                val error = assertFailsWith<RpcException> { FileReadRpc.read(session, path.toString()) }
                assertEquals(
                    kind,
                    error.data!!
                        .jsonObject
                        .getValue("kind")
                        .jsonPrimitive.content,
                )
            }
        }

    private fun withCore(block: suspend (PinnedCoreFixture, HerdrSession) -> Unit) {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(60_000) {
                    val session =
                        HerdrSession.connect(
                            LocalProcessTransport.start(core.transportConfig()),
                            limits = SessionLimits(jsonLine = JsonLineLimits(maxLineBytes = 9 * 1024 * 1024)),
                        )
                    try {
                        block(core, session)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }
}
