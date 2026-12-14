package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val DATA_FRAME = 0
private const val CREDIT_FRAME = 1
private const val CLOSE_FRAME = 2
private const val RESIZE_FRAME = 3
private const val STALLED_FRAME_BYTES = 16 * 1024
private const val STALLED_FRAMES = 24

/**
 * CHANNEL-02: a stream credits Core for exactly the bytes its caller took. Credit follows
 * consumption, so a caller that keeps reading is never stopped at Core's starting window, and a
 * caller that stops reading grants nothing, which is what bounds the bytes Core has in flight.
 */
class ChannelCreditTest {
    @Test
    fun creditsExactlyTheBytesTheCallerReads(): Unit =
        runBlocking {
            val sizes = intArrayOf(258, 7, 11)
            val frames =
                sizes
                    .map { size -> streamFrame(1u, DATA_FRAME, ByteArray(size) { 'a'.code.toByte() }) }
                    .reduce { all, next -> all + next }
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "terminal.attach" -> channelZeroResult(request.requestId(), ATTACH_RESULT) + frames
                        "server.status" -> channelZeroResult(request.requestId(), """{"pid":7}""")
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                session.call("server.status")
                assertTrue(
                    transport.creditFrames().isEmpty(),
                    "a frame nobody read must not be credited: ${transport.creditFrames()}",
                )

                val stream = assertNotNull(session.stream(1u))
                var consumed = 0
                sizes.forEach { size ->
                    assertContentEquals(ByteArray(size) { 'a'.code.toByte() }, stream.nextData())
                    consumed += size
                    assertTrue(
                        creditedBytes(transport) <= consumed,
                        "credit must never run ahead of the bytes the caller took: " +
                            "${creditedBytes(transport)} credited, $consumed consumed",
                    )
                }
                val credits = transport.creditFrames()
                assertTrue(credits.isNotEmpty(), "bytes the caller took must be credited back")
                credits.forEach { credit ->
                    assertEquals(1u, credit.channel, "credit goes to the channel the caller read")
                    assertEquals(CREDIT_PAYLOAD_BYTES, credit.payload.size, "credit carries one u32")
                }
                assertEquals(
                    sizes.sum(),
                    creditedBytes(transport),
                    "every consumed byte is credited exactly once, as a little-endian u32",
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun creditsOnlyTheStreamItReadFrom(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "terminal.attach" -> attachReply(request)
                        "server.status" -> channelZeroResult(request.requestId(), """{"pid":7}""")
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams(terminal = "t1"))
                session.call("terminal.attach", attachParams(terminal = "t2"))
                transport.respond(
                    streamFrame(1u, DATA_FRAME, "one".encodeToByteArray()) +
                        streamFrame(2u, DATA_FRAME, "second".encodeToByteArray()),
                )
                session.call("server.status")

                val second = assertNotNull(session.stream(2u))
                assertContentEquals("second".encodeToByteArray(), second.nextData())
                val credits = transport.creditFrames()
                assertEquals(1, credits.size)
                assertEquals(2u, credits.single().channel)
                assertContentEquals(littleEndianInt("second".length), credits.single().payload)
            } finally {
                session.close()
            }
        }

    @Test
    fun grantsNoCreditForAGridAnnouncement(): Unit =
        runBlocking {
            val paint = "paint".encodeToByteArray()
            val gridThenPaint =
                streamFrame(1u, RESIZE_FRAME, byteArrayOf(80, 0, 24, 0)) +
                    streamFrame(1u, DATA_FRAME, paint)
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "terminal.attach" -> channelZeroResult(request.requestId(), ATTACH_RESULT) + gridThenPaint
                        "server.status" -> channelZeroResult(request.requestId(), """{"pid":7}""")
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                session.call("server.status")
                val stream = assertNotNull(session.stream(1u))
                val resize = assertIs<ChannelEvent.Resize>(withTimeout(1_000) { stream.receive() })
                assertEquals(80.toUShort(), resize.cols)
                assertEquals(24.toUShort(), resize.rows)
                assertTrue(transport.creditFrames().isEmpty(), "a grid announcement carries no output")

                assertContentEquals(paint, stream.nextData())
                val credit = transport.creditFrames().single()
                assertContentEquals(littleEndianInt(paint.size), credit.payload)
            } finally {
                session.close()
            }
        }

    @Test
    fun grantsNoCreditAfterCoreClosedTheChannel(): Unit =
        runBlocking {
            val lastThenClose =
                streamFrame(1u, DATA_FRAME, "last".encodeToByteArray()) +
                    streamFrame(1u, CLOSE_FRAME, EXITED_REASON.encodeToByteArray())
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "terminal.attach" -> channelZeroResult(request.requestId(), ATTACH_RESULT) + lastThenClose
                        "server.status" -> channelZeroResult(request.requestId(), """{"pid":7}""")
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                session.call("server.status")
                val stream = assertNotNull(session.stream(1u))
                assertContentEquals("last".encodeToByteArray(), stream.nextData())
                assertIs<ChannelEvent.Closed>(withTimeout(1_000) { stream.receive() })
                assertTrue(
                    transport.creditFrames().isEmpty(),
                    "a closed channel needs no credit: ${transport.creditFrames()}",
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun keepsTheSessionAliveWhenACallerCancelsMidCredit(): Unit =
        runBlocking {
            val paint = "first-paint".encodeToByteArray()
            val firstPaint = streamFrame(1u, DATA_FRAME, paint)
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "terminal.attach" -> channelZeroResult(request.requestId(), ATTACH_RESULT) + firstPaint
                        "server.status" -> channelZeroResult(request.requestId(), """{"pid":7}""")
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                transport.holdNextWrite()
                val read = async { stream.receive() }
                withTimeout(1_000) { transport.awaitWriteHeld() }
                read.cancel()
                transport.releaseHeldWrite()
                runCatching { withTimeout(1_000) { read.await() } }

                val credit = transport.creditFrames().single()
                assertContentEquals(littleEndianInt(paint.size), credit.payload)
                val status = withTimeout(1_000) { session.call("server.status") }
                assertEquals(
                    7,
                    status.jsonObject
                        .getValue("pid")
                        .jsonPrimitive
                        .content
                        .toInt(),
                    "a cancelled read must not take the session down",
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun coalescesQueuedGridAnnouncements(): Unit =
        runBlocking {
            val announcements =
                (1..100)
                    .map { index -> streamFrame(1u, RESIZE_FRAME, byteArrayOf(index.toByte(), 0, 24, 0)) }
                    .reduce { all, next -> all + next } +
                    streamFrame(1u, RESIZE_FRAME, byteArrayOf(80, 0, 24, 0))
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "terminal.attach" -> channelZeroResult(request.requestId(), ATTACH_RESULT) + announcements
                        "server.status" -> channelZeroResult(request.requestId(), """{"pid":7}""")
                        else -> error("unexpected RPC $method")
                    }
                }
            val session =
                HerdrSession.connect(
                    transport,
                    framed = true,
                    limits = SessionLimits(maxBufferedStreamBytes = 16),
                )
            try {
                session.call("terminal.attach", attachParams())
                session.call("server.status")
                val stream = assertNotNull(session.stream(1u))
                assertEquals(
                    0,
                    stream.bufferedByteCount,
                    "101 grids nobody read keep one pending announcement and take no byte budget",
                )

                val resize = assertIs<ChannelEvent.Resize>(withTimeout(1_000) { stream.receive() })
                assertEquals(80.toUShort(), resize.cols, "the latest grid wins")
                assertEquals(24.toUShort(), resize.rows)

                transport.respond(streamFrame(1u, DATA_FRAME, "paint".encodeToByteArray()))
                assertContentEquals("paint".encodeToByteArray(), stream.nextData())
            } finally {
                session.close()
            }
        }

    @Test
    fun givesUpOnACreditWriteThatCannotComplete(): Unit =
        runBlocking {
            val paint = "first-paint".encodeToByteArray()
            val firstPaint = streamFrame(1u, DATA_FRAME, paint)
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "terminal.attach" -> channelZeroResult(request.requestId(), ATTACH_RESULT) + firstPaint
                        "server.status" -> channelZeroResult(request.requestId(), """{"pid":7}""")
                        else -> error("unexpected RPC $method")
                    }
                }
            val session =
                HerdrSession.connect(
                    transport,
                    framed = true,
                    limits = SessionLimits(requestTimeoutMillis = CREDIT_WRITE_TIMEOUT_MILLIS),
                )
            // A failing read must not cancel this test's own scope, only itself.
            val reads = CoroutineScope(SupervisorJob())
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                transport.holdNextWrite()
                val read = reads.async { stream.receive() }
                withTimeout(1_000) { transport.awaitWriteHeld() }
                read.cancel()
                withTimeout(2_000) { runCatching { read.await() } }

                assertFailsWith<SessionException> { session.call("server.status") }
            } finally {
                reads.cancel()
                session.close()
            }
        }

    @Test
    fun keepsChannelZeroAnsweringWhileAStreamIsStalled(): Unit =
        runBlocking {
            val frames =
                (1..STALLED_FRAMES)
                    .map { streamFrame(1u, DATA_FRAME, ByteArray(STALLED_FRAME_BYTES) { 's'.code.toByte() }) }
                    .reduce { all, next -> all + next }
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "terminal.attach" -> channelZeroResult(request.requestId(), ATTACH_RESULT) + frames
                        "server.status" -> channelZeroResult(request.requestId(), """{"pid":7}""")
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                val status = withTimeout(2_000) { session.call("server.status") }
                assertEquals(
                    7,
                    status.jsonObject
                        .getValue("pid")
                        .jsonPrimitive.content
                        .toInt(),
                    "a stalled stream must not hold up channel 0",
                )

                val stream = assertNotNull(session.stream(1u))
                repeat(STALLED_FRAMES) {
                    assertContentEquals(ByteArray(STALLED_FRAME_BYTES) { 's'.code.toByte() }, stream.nextData())
                }
            } finally {
                session.close()
            }
        }
}

private const val CREDIT_PAYLOAD_BYTES = 4
private const val CREDIT_WRITE_TIMEOUT_MILLIS = 100L

private val CREDIT_KIND: UByte = CREDIT_FRAME.toUByte()

private fun ScriptedTransport.creditFrames(): List<BinaryFrame> = framesSent().filter { it.kind == CREDIT_KIND }

private fun creditedBytes(transport: ScriptedTransport): Int =
    transport.creditFrames().sumOf {
        littleEndianToInt(it.payload)
    }

private fun littleEndianToInt(bytes: ByteArray): Int =
    (bytes[0].toInt() and 0xff) or
        ((bytes[1].toInt() and 0xff) shl 8) or
        ((bytes[2].toInt() and 0xff) shl 16) or
        ((bytes[3].toInt() and 0xff) shl 24)

private fun littleEndianInt(value: Int): ByteArray =
    byteArrayOf(
        (value and 0xff).toByte(),
        ((value shr 8) and 0xff).toByte(),
        ((value shr 16) and 0xff).toByte(),
        ((value shr 24) and 0xff).toByte(),
    )

private suspend fun ChannelStream.nextData(): ByteArray =
    withTimeout(1_000) {
        assertIs<ChannelEvent.Data>(receive()).bytes
    }

private fun attachReply(request: JsonObject): ByteArray =
    channelZeroResult(
        request.requestId(),
        """{"channel":${request.terminalChannel()}}""",
    )

private fun JsonObject.terminalChannel(): Int =
    when (
        getValue("params")
            .jsonObject
            .getValue("terminal")
            .jsonPrimitive
            .content
    ) {
        "t1" -> 1
        "t2" -> 2
        else -> error("unexpected terminal")
    }

private fun attachParams(terminal: String = "t1"): JsonObject =
    Json.parseToJsonElement("""{"cols":80,"rows":24,"terminal":"$terminal"}""").jsonObject

private fun channelZeroResult(
    id: Long,
    result: String,
): ByteArray =
    BinaryFrameCodec().encode(
        BinaryFrame(
            0u,
            DATA_FRAME.toUByte(),
            """{"jsonrpc":"2.0","id":$id,"result":$result}""".encodeToByteArray(),
        ),
    )

private fun streamFrame(
    channel: UInt,
    kind: Int,
    payload: ByteArray,
): ByteArray = BinaryFrameCodec().encode(BinaryFrame(channel, kind.toUByte(), payload))

private const val ATTACH_RESULT = """{"automatic_input":true,"channel":1,"resize_notifications":false,"terminal":{}}"""
private const val EXITED_REASON = """{"exit_code":0,"finished_ms":17,"reason":"exited","signal":null}"""
