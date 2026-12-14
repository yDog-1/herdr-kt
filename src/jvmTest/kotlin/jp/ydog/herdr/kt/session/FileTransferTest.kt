package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

private fun patterned(size: Int): ByteArray = ByteArray(size) { index -> ((index * 31 + 7) and 0xFF).toByte() }

private fun channelZeroResult(
    id: Long,
    result: String,
): ByteArray =
    BinaryFrameCodec().encode(
        BinaryFrame(0u, 0u, """{"jsonrpc":"2.0","id":$id,"result":$result}""".encodeToByteArray()),
    )

/** A framed scripted session that records every request beyond `hello` and answers with a result JSON. */
private class TransferScript(
    private val answer: suspend (String, JsonObject) -> String,
) {
    val transport =
        ScriptedTransport { request, _ ->
            val id = request.requestId()
            val method = request.methodName()
            if (method == "hello") {
                plainResult(id, helloResult(framed = true))
            } else {
                val params = request.getValue("params").jsonObject
                requests += method to params
                channelZeroResult(id, answer(method, params))
            }
        }

    val requests = mutableListOf<Pair<String, JsonObject>>()

    val methods: List<String> get() = requests.map { (method, _) -> method }

    suspend fun connect(): HerdrSession = HerdrSession.connect(transport, framed = true)
}

private fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

private fun JsonObject.unsigned(name: String): ULong = text(name).toULong()

/**
 * TRANSFER-01: the chunked `terminal.put_*` pipeline and the `file.write` boundary, held to the pinned
 * contract before and after bytes reach Core.
 */
class FileTransferTest {
    @Test
    fun splitsAFileAtTheOneMebibytePieceBoundary(): Unit =
        runBlocking {
            val payload = patterned(2_621_440)
            val transfer = "0123456789abcdef"
            var begunBytes = 0uL
            val script =
                TransferScript { method, params ->
                    when (method) {
                        "terminal.put_begin" -> {
                            begunBytes = params.unsigned("bytes")
                            """{"transfer":"${params.text("transfer")}"}"""
                        }

                        "terminal.put_chunk" -> {
                            val data = Base64.Default.decode(params.text("data"))
                            """{"bytes":${params.unsigned("offset") + data.size.toULong()}}"""
                        }

                        "terminal.put_finish" -> {
                            """{"path":"/state/files/t7/pic.bin","bytes":$begunBytes}"""
                        }

                        else -> {
                            error("unexpected RPC $method")
                        }
                    }
                }
            val session = script.connect()
            try {
                val result = session.putFile(terminal = "t7", name = "pic.bin", bytes = payload, transfer = transfer)
                val pieces = script.requests.filter { (method, _) -> method == "terminal.put_chunk" }
                assertEquals(
                    listOf(
                        "terminal.put_begin",
                        "terminal.put_chunk",
                        "terminal.put_chunk",
                        "terminal.put_chunk",
                        "terminal.put_finish",
                    ),
                    script.methods,
                )
                assertEquals(
                    listOf(1_048_576, 1_048_576, 524_288),
                    pieces.map { (_, params) -> Base64.Default.decode(params.text("data")).size },
                )
                assertEquals(
                    listOf(0uL, 1_048_576uL, 2_097_152uL),
                    pieces.map { (_, params) -> params.unsigned("offset") },
                )
                val reassembled =
                    pieces.flatMap { (_, params) -> Base64.Default.decode(params.text("data")).toList() }.toByteArray()
                assertContentEquals(payload, reassembled)
                assertEquals(2_621_440uL, result.bytes)
                assertEquals("/state/files/t7/pic.bin", result.path)
            } finally {
                session.close()
            }
        }

    @Test
    fun acceptsTheEightMebibyteBoundaryInEightPieces(): Unit =
        runBlocking {
            val payload = patterned(MAX_TRANSFER_BYTES)
            var begunBytes = 0uL
            val script =
                TransferScript { method, params ->
                    when (method) {
                        "terminal.put_begin" -> {
                            begunBytes = params.unsigned("bytes")
                            """{"transfer":"${params.text("transfer")}"}"""
                        }

                        "terminal.put_chunk" -> {
                            val data = Base64.Default.decode(params.text("data"))
                            """{"bytes":${params.unsigned("offset") + data.size.toULong()}}"""
                        }

                        "terminal.put_finish" -> {
                            """{"path":"/state/files/t7/big.bin","bytes":$begunBytes}"""
                        }

                        else -> {
                            error("unexpected RPC $method")
                        }
                    }
                }
            val session = script.connect()
            try {
                val result = session.putFile(terminal = "t7", name = "big.bin", bytes = payload)
                assertEquals(8, script.requests.count { (method, _) -> method == "terminal.put_chunk" })
                assertEquals(8_388_608uL, result.bytes)
            } finally {
                session.close()
            }
        }

    @Test
    fun putsAnEmptyFileWithoutAPiece(): Unit =
        runBlocking {
            var begunBytes = 0uL
            val script =
                TransferScript { method, params ->
                    when (method) {
                        "terminal.put_begin" -> {
                            begunBytes = params.unsigned("bytes")
                            """{"transfer":"${params.text("transfer")}"}"""
                        }

                        "terminal.put_finish" -> {
                            """{"path":"/state/files/t7/empty.bin","bytes":$begunBytes}"""
                        }

                        else -> {
                            error("unexpected RPC $method")
                        }
                    }
                }
            val session = script.connect()
            try {
                val result = session.putFile(terminal = "t7", name = "empty.bin", bytes = ByteArray(0))
                assertEquals(listOf("terminal.put_begin", "terminal.put_finish"), script.methods)
                assertEquals(0uL, result.bytes)
            } finally {
                session.close()
            }
        }

    @Test
    fun refusesAPayloadAboveEightMebibytesBeforeAnyRequest(): Unit =
        runBlocking {
            val script = TransferScript { method, _ -> error("unexpected RPC $method") }
            val session = script.connect()
            try {
                val failure =
                    assertFailsWith<FileTransferException> {
                        session.putFile(terminal = "t7", name = "big.bin", bytes = ByteArray(MAX_TRANSFER_BYTES + 1))
                    }
                assertTrue(failure.message.orEmpty().contains("8388608"), failure.message)
                assertTrue(script.methods.isEmpty(), "refused after sending ${script.methods}")
            } finally {
                session.close()
            }
        }

    @Test
    fun refusesATransferHandleOutsideSixteenToSixtyFourHexDigits(): Unit =
        runBlocking {
            val script = TransferScript { method, _ -> error("unexpected RPC $method") }
            val session = script.connect()
            try {
                for (bad in listOf("", "0123456789abcde", "a".repeat(65), "0123456789abcdefg", "../0123456789abcd")) {
                    assertFailsWith<FileTransferException>("handle '$bad'") {
                        session.putFile(terminal = "t7", name = "x", bytes = ByteArray(1), transfer = bad)
                    }
                }
                assertTrue(script.methods.isEmpty(), "refused after sending ${script.methods}")
            } finally {
                session.close()
            }
        }

    @Test
    fun acceptsAnUppercaseHexHandleThatCoreAllows(): Unit =
        runBlocking {
            val script =
                TransferScript { method, params ->
                    when (method) {
                        "terminal.put_begin" -> """{"transfer":"${params.text("transfer")}"}"""
                        "terminal.put_chunk" -> """{"bytes":1}"""
                        "terminal.put_finish" -> """{"path":"/p","bytes":1}"""
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = script.connect()
            try {
                session.putFile(terminal = "t7", name = "x", bytes = byteArrayOf(1), transfer = "ABCDEF0123456789")
                assertEquals(
                    "ABCDEF0123456789",
                    script.requests
                        .first()
                        .second
                        .text("transfer"),
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun abortsWhenTheCallerIsCancelledBeforeTheBeginAnswers(): Unit =
        runBlocking {
            val beginArrived = CompletableDeferred<Unit>()
            var aborted: String? = null
            val transport =
                ScriptedTransport { request, _ ->
                    val id = request.requestId()
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(id, helloResult(framed = true))
                        }

                        "terminal.put_begin" -> {
                            beginArrived.complete(Unit)
                            null
                        }

                        "terminal.put_abort" -> {
                            aborted = request.getValue("params").jsonObject.text("transfer")
                            channelZeroResult(id, "{}")
                        }

                        else -> {
                            error("unexpected RPC ${request.methodName()}")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val upload =
                    launch(Dispatchers.Default) {
                        session.putFile(
                            terminal = "t7",
                            name = "x",
                            bytes = byteArrayOf(1),
                            transfer = "0123456789abcdef",
                        )
                    }
                withTimeout(5_000) { beginArrived.await() }
                upload.cancel()
                upload.join()
                assertTrue(upload.isCancelled, "the caller's cancellation must reach the upload")
                assertEquals(
                    listOf("hello", "terminal.put_begin", "terminal.put_abort"),
                    transport.sentMethods,
                    "a begin whose answer never came may have begun a part, so it is given up",
                )
                assertEquals("0123456789abcdef", aborted, "the abort names the transfer asked for")
            } finally {
                session.close()
            }
        }

    @Test
    fun suppressesAFailedAbortOnTheOriginalFailure(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    val id = request.requestId()
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(id, helloResult(framed = true))
                        }

                        "terminal.put_begin" -> {
                            channelZeroResult(id, """{"transfer":"0123456789abcdef"}""")
                        }

                        "terminal.put_chunk" -> {
                            channelZeroResult(id, """{"bytes":0}""")
                        }

                        "terminal.put_abort" -> {
                            val envelope =
                                """{"jsonrpc":"2.0","id":$id,"error":{"code":-32000,"message":"no put here",""" +
                                    """"data":{"kind":"not_found"}}}"""
                            BinaryFrameCodec().encode(BinaryFrame(0u, 0u, envelope.encodeToByteArray()))
                        }

                        else -> {
                            error("unexpected RPC ${request.methodName()}")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val failure =
                    assertFailsWith<FileTransferException> {
                        session.putFile(
                            terminal = "t7",
                            name = "x",
                            bytes = patterned(1_048_576),
                            transfer = "0123456789abcdef",
                        )
                    }
                assertTrue(failure.message.orEmpty().contains("acknowledged 0 bytes"), failure.message)
                val suppressed = failure.suppressed.singleOrNull()
                assertIs<RpcException>(suppressed, "a failed abort is suppressed on the original failure")
                assertEquals("no put here", suppressed.message)
            } finally {
                session.close()
            }
        }

    @Test
    fun failsWhenCoreEchoesAnotherHandle(): Unit =
        runBlocking {
            val script =
                TransferScript { method, _ ->
                    when (method) {
                        "terminal.put_begin" -> """{"transfer":"fedcba9876543210"}"""
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = script.connect()
            try {
                val failure =
                    assertFailsWith<FileTransferException> {
                        session.putFile(
                            terminal = "t7",
                            name = "x",
                            bytes = byteArrayOf(1),
                            transfer = "0123456789abcdef",
                        )
                    }
                assertTrue(failure.message.orEmpty().contains("fedcba9876543210"), failure.message)
                assertEquals(listOf("terminal.put_begin"), script.methods)
            } finally {
                session.close()
            }
        }

    @Test
    fun refusesTheChunkedUploadOnAPlainConnection(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    check(request.methodName() == "hello")
                    plainResult(request.requestId(), helloResult(framed = false))
                }
            val session = HerdrSession.connect(transport)
            try {
                val failure =
                    assertFailsWith<FileTransferException> {
                        session.putFile(terminal = "t7", name = "x", bytes = byteArrayOf(1))
                    }
                assertTrue(failure.message.orEmpty().contains("framed"), failure.message)
                assertEquals(listOf("hello"), transport.sentMethods)
            } finally {
                session.close()
            }
        }

    @Test
    fun failsWhenCoreAcknowledgesFewerBytesThanSentAndAbortsThePart(): Unit =
        runBlocking {
            val script =
                TransferScript { method, _ ->
                    when (method) {
                        "terminal.put_begin" -> """{"transfer":"0123456789abcdef"}"""
                        "terminal.put_chunk" -> """{"bytes":0}"""
                        "terminal.put_abort" -> "{}"
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = script.connect()
            try {
                val failure =
                    assertFailsWith<FileTransferException> {
                        session.putFile(
                            terminal = "t7",
                            name = "x",
                            bytes = patterned(2_097_152),
                            transfer = "0123456789abcdef",
                        )
                    }
                assertTrue(failure.message.orEmpty().contains("acknowledged 0 bytes"), failure.message)
                assertTrue(failure.message.orEmpty().contains("ending at 1048576"), failure.message)
                assertEquals(
                    listOf("terminal.put_begin", "terminal.put_chunk", "terminal.put_abort"),
                    script.methods,
                )
                assertEquals(
                    "0123456789abcdef",
                    script.requests
                        .last()
                        .second
                        .text("transfer"),
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun abortsItsBegunTransferWhenTheCallerIsCancelled(): Unit =
        runBlocking {
            val pieceArrived = CompletableDeferred<Unit>()
            var aborted: String? = null
            val transport =
                ScriptedTransport { request, _ ->
                    val id = request.requestId()
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(id, helloResult(framed = true))
                        }

                        "terminal.put_begin" -> {
                            channelZeroResult(id, """{"transfer":"0123456789abcdef"}""")
                        }

                        "terminal.put_chunk" -> {
                            pieceArrived.complete(Unit)
                            null
                        }

                        "terminal.put_abort" -> {
                            aborted = request.getValue("params").jsonObject.text("transfer")
                            channelZeroResult(id, "{}")
                        }

                        else -> {
                            error("unexpected RPC ${request.methodName()}")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val upload =
                    launch(Dispatchers.Default) {
                        session.putFile(
                            terminal = "t7",
                            name = "x",
                            bytes = patterned(2_097_152),
                            transfer = "0123456789abcdef",
                        )
                    }
                withTimeout(5_000) { pieceArrived.await() }
                upload.cancel()
                upload.join()
                assertTrue(upload.isCancelled, "the caller's cancellation must reach the upload")
                assertEquals(
                    listOf("hello", "terminal.put_begin", "terminal.put_chunk", "terminal.put_abort"),
                    transport.sentMethods,
                    "an upload the caller walked away from aborts its begun part",
                )
                assertEquals("0123456789abcdef", aborted, "the abort names the transfer begun")
                assertEquals(false, transport.closed, "a cancelled wait leaves the connection usable")
            } finally {
                session.close()
            }
        }

    @Test
    fun doesNotAbortATransferCoreRefusedToBegin(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    val id = request.requestId()
                    if (request.methodName() == "hello") {
                        plainResult(id, helloResult(framed = true))
                    } else {
                        val envelope =
                            """{"jsonrpc":"2.0","id":$id,"error":{"code":-32602,"message":"invalid_params",""" +
                                """"data":{"kind":"invalid_params"}}}"""
                        BinaryFrameCodec().encode(BinaryFrame(0u, 0u, envelope.encodeToByteArray()))
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val failure =
                    assertFailsWith<RpcException> {
                        session.putFile(
                            terminal = "t7",
                            name = "x",
                            bytes = byteArrayOf(1),
                            transfer = "0123456789abcdef",
                        )
                    }
                assertEquals("invalid_params", failure.message)
                assertEquals(
                    listOf("hello", "terminal.put_begin"),
                    transport.sentMethods,
                    "nothing began, so nothing to abort",
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun failsWhenTheFinishedPutReportsAnotherSize(): Unit =
        runBlocking {
            val script =
                TransferScript { method, _ ->
                    when (method) {
                        "terminal.put_begin" -> """{"transfer":"0123456789abcdef"}"""
                        "terminal.put_chunk" -> """{"bytes":1}"""
                        "terminal.put_finish" -> """{"path":"/p","bytes":2}"""
                        "terminal.put_abort" -> "{}"
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = script.connect()
            try {
                val failure =
                    assertFailsWith<FileTransferException> {
                        session.putFile(
                            terminal = "t7",
                            name = "x",
                            bytes = byteArrayOf(1),
                            transfer = "0123456789abcdef",
                        )
                    }
                assertTrue(failure.message.orEmpty().contains("not the 1 begun"), failure.message)
                assertEquals(
                    listOf("terminal.put_begin", "terminal.put_chunk", "terminal.put_finish", "terminal.put_abort"),
                    script.methods,
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun writesBytesAsBase64AndRefusesMoreThanEightMebibytes(): Unit =
        runBlocking {
            val payload = "hello from a byte array\n".encodeToByteArray()
            val script =
                TransferScript { method, params ->
                    when (method) {
                        "file.write" -> {
                            val written = Base64.Default.decode(params.text("data")).size
                            """{"path":"${params.text("path")}","bytes":$written}"""
                        }

                        else -> {
                            error("unexpected RPC $method")
                        }
                    }
                }
            val session = script.connect()
            try {
                val result =
                    session.writeFile(
                        path = "/home/x/notes.txt",
                        bytes = payload,
                        cwd = OptionalNullable.Value("/home/x"),
                    )
                val (method, params) = script.requests.single()
                assertEquals("file.write", method)
                assertContentEquals(payload, Base64.Default.decode(params.text("data")))
                assertEquals("/home/x/notes.txt", params.text("path"))
                assertEquals("/home/x", (params["cwd"] as? JsonPrimitive)?.content)
                assertEquals(payload.size.toULong(), result.bytes)
                val failure =
                    assertFailsWith<FileTransferException> {
                        session.writeFile(path = "/home/x/big", bytes = ByteArray(MAX_TRANSFER_BYTES + 1))
                    }
                assertTrue(failure.message.orEmpty().contains("8388608"), failure.message)
                assertEquals(1, script.requests.size, "the refused write sent a request")
            } finally {
                session.close()
            }
        }

    @Test
    fun writesAtTheGivenPathAndRunsNothing(): Unit =
        runBlocking {
            val script =
                TransferScript { method, params ->
                    when (method) {
                        "file.write" -> """{"path":"${params.text("path")}","bytes":1}"""
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = script.connect()
            try {
                session.writeFile(path = "notes.txt", bytes = byteArrayOf(1), cwd = OptionalNullable.Value("/w"))
                session.writeFile(path = "/w/../abs/notes.txt", bytes = byteArrayOf(1))
                val (relative, absolute) = script.requests
                assertEquals("file.write", relative.first)
                assertEquals("notes.txt", relative.second.text("path"), "a relative path stays as given")
                assertEquals(
                    "/w",
                    (relative.second["cwd"] as? JsonPrimitive)?.content,
                    "the cwd is passed through, never applied by the SDK",
                )
                assertEquals("/w/../abs/notes.txt", absolute.second.text("path"), "an absolute path is not rewritten")
                assertEquals(null, absolute.second["cwd"], "an omitted cwd stays omitted")
                assertEquals(2, script.methods.count { it == "file.write" }, "a write sends only the write")
                assertTrue(
                    script.methods.none { it == "terminal.run" || it == "machine.exec" },
                    "writing a file never runs it: ${script.methods}",
                )
            } finally {
                session.close()
            }
        }
}
