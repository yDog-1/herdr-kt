package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.protocol.JsonLineException
import jp.ydog.herdr.kt.protocol.JsonLineLimits
import jp.ydog.herdr.kt.rpc.generated.FileReadResult
import jp.ydog.herdr.kt.rpc.generated.FileReadRpc
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.RpcOutcomeUnknownException
import jp.ydog.herdr.kt.session.SessionException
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PinnedCoreFileReadSdkInteropTest {
    @Test
    fun readsLinesAndRejectsInvalidRanges() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(60_000) {
                    val session =
                        HerdrSession.connect(
                            LocalProcessTransport.start(core.transportConfig()),
                            limits = SessionLimits(jsonLine = JsonLineLimits(maxLineBytes = 9 * 1024 * 1024)),
                        )
                    try {
                        val four = core.scratch.resolve("four.txt")
                        Files.writeString(four, listOf("1", "2", "3", "4").joinToString("\n"))
                        val part =
                            FileReadRpc.read(
                                session,
                                four.toString(),
                                offset = OptionalNullable.Value(2u),
                                limit = OptionalNullable.Value(2u),
                            )
                        assertEquals(FileReadResult("2\n3\n", 2u, 3u, 4u), part)
                        assertFinalLineAndEmptyPage(session, four.toString())
                        val empty = core.scratch.resolve("empty.txt")
                        Files.writeString(empty, "")
                        assertEquals(FileReadResult("", 1u, 0u, 0u), FileReadRpc.read(session, empty.toString()))
                        for (offset in listOf(0uL, 5uL)) {
                            val error =
                                assertFailsWith<RpcException> {
                                    FileReadRpc.read(session, four.toString(), offset = OptionalNullable.Value(offset))
                                }
                            assertEquals(-32602, error.code)
                            assertEquals(
                                "invalid_params",
                                error.data!!
                                    .jsonObject
                                    .getValue("kind")
                                    .jsonPrimitive.content,
                            )
                        }
                        val utf8Line = "é".repeat(2_097_150) + "\n"
                        val capped = core.scratch.resolve("capped.txt")
                        Files.writeString(capped, utf8Line + utf8Line + "end")
                        assertEquals(FileReadResult(utf8Line, 1u, 1u, 3u), FileReadRpc.read(session, capped.toString()))
                        val control = core.scratch.resolve("control.txt")
                        Files.writeString(control, "\u0001".repeat(1_398_102) + "\n")
                        val error = assertFailsWith<RpcException> { FileReadRpc.read(session, control.toString()) }
                        assertEquals(-32602, error.code)
                        assertEquals(
                            "invalid_params",
                            error.data!!
                                .jsonObject
                                .getValue("kind")
                                .jsonPrimitive.content,
                        )
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    @Test
    fun plainReadPagesFitButWholeReplyExceedsDefaultLineLimit() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(60_000) {
                    // Each page fits the SDK's 1 MiB default; together they exceed it but fit Core's RPC budget.
                    val first = "a".repeat(600_000) + "\n"
                    val second = "b".repeat(600_000) + "\n"
                    val whole = first + second
                    val path = core.scratch.resolve("two-large-lines.txt")
                    Files.writeString(path, whole)
                    val session =
                        HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = false)
                    try {
                        val pageSize = OptionalNullable.Value(1uL)
                        assertEquals(
                            FileReadResult(first, 1u, 1u, 2u),
                            FileReadRpc.read(session, path.toString(), limit = pageSize),
                        )
                        assertEquals(
                            FileReadResult(second, 2u, 2u, 2u),
                            FileReadRpc.read(
                                session,
                                path.toString(),
                                offset = OptionalNullable.Value(2u),
                                limit = pageSize,
                            ),
                        )
                        val unconfirmed =
                            assertFailsWith<RpcOutcomeUnknownException> { FileReadRpc.read(session, path.toString()) }
                        assertEquals("file.read", unconfirmed.method)
                        val causes = generateSequence(unconfirmed.cause) { it.cause }
                        assertTrue(causes.any { it is JsonLineException })
                        assertTrue(session.isClosed)
                        val closed =
                            assertFailsWith<SessionException> {
                                FileReadRpc.read(session, path.toString(), limit = pageSize)
                            }
                        assertFalse(closed is RpcOutcomeUnknownException)
                    } finally {
                        session.close()
                    }

                    val largerSession =
                        HerdrSession.connect(
                            LocalProcessTransport.start(core.transportConfig()),
                            framed = false,
                            limits = SessionLimits(jsonLine = JsonLineLimits(maxLineBytes = 2 * 1024 * 1024)),
                        )
                    try {
                        assertEquals(
                            FileReadResult(whole, 1u, 2u, 2u),
                            FileReadRpc.read(largerSession, path.toString()),
                        )
                    } finally {
                        largerSession.close()
                    }
                }
            }
        }
    }

    private suspend fun assertFinalLineAndEmptyPage(
        session: HerdrSession,
        path: String,
    ) {
        assertEquals(
            FileReadResult("4", 4u, 4u, 4u),
            FileReadRpc.read(session, path, offset = OptionalNullable.Value(4u)),
        )
        assertEquals(
            FileReadResult("", 4u, 3u, 4u),
            FileReadRpc.read(
                session,
                path,
                offset = OptionalNullable.Value(4u),
                limit = OptionalNullable.Value(0u),
            ),
        )
    }
}
