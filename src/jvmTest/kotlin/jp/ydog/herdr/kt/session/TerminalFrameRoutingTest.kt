package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.rpc.generated.Display
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val RPC_CHANNEL = 0u
private const val DATA_KIND = 0
private const val CLOSE_KIND = 2
private const val RESIZE_KIND = 3
private const val FOCUS_KIND = 4
private const val FACTS_KIND = 5
private const val AUTOMATIC_INPUT_KIND = 6
private const val UNKNOWN_KIND = 99

/**
 * TERMINAL-01 frame routing: RESIZE reaches the attach stream in wire order, a viewer sends
 * RESIZE, FOCUS and FACTS on it, and the attach `resize_notifications` opt-in is honoured.
 */
class TerminalFrameRoutingTest {
    @Test
    fun queuedDataPrecedesRepeatedCoreClose(): Unit =
        runBlocking {
            val payload = "queued".encodeToByteArray()
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), ATTACH_RESULT) +
                                streamFrame(1u, DATA_KIND, payload) +
                                streamFrame(1u, CLOSE_KIND, ByteArray(0))
                        }

                        "server.status" -> {
                            channelZeroResult(request.requestId(), """{"pid":7}""")
                        }

                        else -> {
                            error("unexpected RPC ${request.methodName()}")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                session.call("server.status")
                val stream = assertNotNull(session.stream(1u))
                assertContentEquals(payload, stream.nextData())
                assertEquals(null, assertIs<ChannelEvent.Closed>(withTimeout(1_000) { stream.receive() }).reason)
                assertEquals(null, assertIs<ChannelEvent.Closed>(withTimeout(1_000) { stream.receive() }).reason)
                stream.close()
                assertTrue(transport.framesSent().none { it.channel == 1u && it.kind.toInt() == 1 })
            } finally {
                session.close()
            }
        }

    @Test
    fun confirmedCloseSurvivesLaterTransportFailure(): Unit =
        runBlocking {
            val payload = "queued".encodeToByteArray()
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), ATTACH_RESULT) +
                                streamFrame(1u, DATA_KIND, payload) +
                                streamFrame(1u, CLOSE_KIND, EXITED_REASON.encodeToByteArray())
                        }

                        "server.status" -> {
                            channelZeroResult(request.requestId(), """{"pid":7}""")
                        }

                        else -> {
                            error("unexpected RPC ${request.methodName()}")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                session.call("server.status")
                transport.failRead(IOException("scripted transport failure"))
                withTimeout(1_000) { transport.awaitClosed() }

                val first = runCatching { withTimeout(1_000) { stream.receive() } }
                assertEquals(
                    "queued",
                    (first.getOrNull() as? ChannelEvent.Data)?.bytes?.decodeToString(),
                    first.exceptionOrNull()?.toString(),
                )
                repeat(2) {
                    val closed = assertIs<ChannelEvent.Closed>(withTimeout(1_000) { stream.receive() })
                    assertEquals("exited", closed.reason?.reason)
                    assertEquals(0, closed.reason?.exitCode)
                }
                val writeFailure = assertFailsWith<SessionException> { stream.write(byteArrayOf(1)) }
                assertEquals("Channel 1 is closed", writeFailure.message)
                stream.close()
                stream.close()
                assertTrue(transport.framesSent().none { it.channel == 1u && it.kind.toInt() == 1 })
                assertTrue(transport.framesSent().none { it.channel == 1u && it.kind.toInt() == CLOSE_KIND })
            } finally {
                session.close()
            }
        }

    @Test
    fun failedStreamReportsFailureInsteadOfClose(): Unit =
        runBlocking {
            val (session, stream, transport) = attachToScriptedCore()
            try {
                transport.failRead(IOException("scripted transport failure"))
                val failure = assertFailsWith<SessionException> { withTimeout(1_000) { stream.receive() } }
                assertTrue(messagesOf(failure).contains("scripted transport failure"))
                assertTrue(
                    messagesOf(assertFailsWith<SessionException> { stream.close() })
                        .contains("scripted transport failure"),
                )
                assertTrue(
                    messagesOf(assertFailsWith<SessionException> { stream.write(byteArrayOf(1)) })
                        .contains("scripted transport failure"),
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun routesResizeToItsStreamInWireOrder(): Unit =
        runBlocking {
            val paint = "paint".encodeToByteArray()
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), ATTACH_RESULT) +
                                streamFrame(1u, RESIZE_KIND, resizePayload(100u, 40u)) +
                                streamFrame(1u, DATA_KIND, paint)
                        }

                        else -> {
                            error("unexpected RPC ${request.methodName()}")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))

                val resize = assertIs<ChannelEvent.Resize>(withTimeout(1_000) { stream.receive() })
                assertEquals(100u.toUShort(), resize.cols)
                assertEquals(40u.toUShort(), resize.rows)
                val data = assertIs<ChannelEvent.Data>(withTimeout(1_000) { stream.receive() })
                assertContentEquals(paint, data.bytes)
            } finally {
                session.close()
            }
        }

    @Test
    fun sendsResizeAsTwoLittleEndianCellsOnItsChannel(): Unit =
        runBlocking {
            val (session, stream, transport) = attachToScriptedCore()
            try {
                stream.resize(300u.toUShort(), 700u.toUShort())
                val frame = withTimeout(1_000) { transport.awaitSentFrame { it.kind.toInt() == RESIZE_KIND } }
                assertEquals(1u, frame.channel)
                assertContentEquals(
                    byteArrayOf(0x2c, 0x01, 0xbc.toByte(), 0x02),
                    frame.payload,
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun sendsFocusAsOneByte(): Unit =
        runBlocking {
            val (session, stream, transport) = attachToScriptedCore()
            try {
                stream.focus(gained = true)
                val gained = withTimeout(1_000) { transport.awaitSentFrame { it.kind.toInt() == FOCUS_KIND } }
                assertEquals(1u, gained.channel)
                assertContentEquals(byteArrayOf(1), gained.payload)

                stream.focus(gained = false)
                val lost =
                    withTimeout(1_000) {
                        transport.awaitSentFrame {
                            it.kind.toInt() == FOCUS_KIND && it.payload.contentEquals(byteArrayOf(0))
                        }
                    }
                assertContentEquals(byteArrayOf(0), lost.payload)
            } finally {
                session.close()
            }
        }

    @Test
    fun sendsDisplayFactsAsTheDisplayObject(): Unit =
        runBlocking {
            val (session, stream, transport) = attachToScriptedCore()
            try {
                stream.displayFacts(
                    Display(
                        bg = OptionalNullable.Value("#112233"),
                        cell = OptionalNullable.Value(listOf(7u, 14u)),
                        cursor = OptionalNullable.Value("#778899"),
                        fg = OptionalNullable.Value("#445566"),
                    ),
                )
                val frame = withTimeout(1_000) { transport.awaitSentFrame { it.kind.toInt() == FACTS_KIND } }
                assertEquals(1u, frame.channel)
                val display = Json.parseToJsonElement(frame.payload.decodeToString()).jsonObject
                assertEquals(
                    Json.parseToJsonElement("""{"bg":"#112233","cell":[7,14],"cursor":"#778899","fg":"#445566"}"""),
                    display,
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun rejectsADisplayCellThatIsNotAPair(): Unit =
        runBlocking {
            val (session, stream, _) = attachToScriptedCore()
            try {
                assertFailsWith<IllegalArgumentException> {
                    stream.displayFacts(Display(cell = OptionalNullable.Value(listOf(7u))))
                }
                assertFailsWith<IllegalArgumentException> {
                    stream.displayFacts(Display(cell = OptionalNullable.Value(listOf(7u, 14u, 21u))))
                }
            } finally {
                session.close()
            }
        }

    @Test
    fun acceptsTheResizeOptInAndRoutesTheGrid(): Unit =
        runBlocking {
            var sentParams: JsonObject? = null
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            sentParams = request["params"]?.jsonObject
                            channelZeroResult(request.requestId(), OBSERVER_ATTACH_RESULT) +
                                streamFrame(1u, RESIZE_KIND, resizePayload(80u, 24u))
                        }

                        else -> {
                            error("unexpected RPC ${request.methodName()}")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams(resizeNotifications = true))
                assertEquals(
                    JsonPrimitive(true),
                    sentParams?.get("resize_notifications"),
                    "the opt-in must reach Core",
                )
                val stream = assertNotNull(session.stream(1u))
                val resize = assertIs<ChannelEvent.Resize>(withTimeout(1_000) { stream.receive() })
                assertEquals(80u.toUShort(), resize.cols)
                assertEquals(24u.toUShort(), resize.rows)
            } finally {
                session.close()
            }
        }

    @Test
    fun keepsAResizeThatFollowsDataAlreadyQueued(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), ATTACH_RESULT) +
                                streamFrame(1u, DATA_KIND, "abc".encodeToByteArray()) +
                                streamFrame(1u, RESIZE_KIND, resizePayload(90u, 30u))
                        }

                        else -> {
                            error("unexpected RPC ${request.methodName()}")
                        }
                    }
                }
            val session =
                HerdrSession.connect(transport, framed = true, limits = SessionLimits(maxBufferedStreamBytes = 3))
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                assertContentEquals("abc".encodeToByteArray(), stream.nextData())

                // With the three buffered bytes gone, one more byte must fit. A RESIZE counted against
                // the budget would leave four bytes held and fail this stream instead.
                transport.respond(streamFrame(1u, DATA_KIND, "d".encodeToByteArray()))
                val resize = assertIs<ChannelEvent.Resize>(withTimeout(1_000) { stream.receive() })
                assertEquals(90u.toUShort(), resize.cols, "a RESIZE does not consume the byte budget")
                assertEquals(30u.toUShort(), resize.rows)
                assertContentEquals("d".encodeToByteArray(), stream.nextData())
            } finally {
                session.close()
            }
        }

    @Test
    fun acceptsOneFrameLargerThanTheBudgetBehindAQueuedResize(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), ATTACH_RESULT) +
                                streamFrame(1u, RESIZE_KIND, resizePayload(90u, 30u)) +
                                streamFrame(1u, DATA_KIND, "abcd".encodeToByteArray())
                        }

                        else -> {
                            error("unexpected RPC ${request.methodName()}")
                        }
                    }
                }
            val session =
                HerdrSession.connect(transport, framed = true, limits = SessionLimits(maxBufferedStreamBytes = 3))
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                assertIs<ChannelEvent.Resize>(withTimeout(1_000) { stream.receive() })
                assertContentEquals(
                    "abcd".encodeToByteArray(),
                    stream.nextData(),
                    "a queued RESIZE must not turn the first DATA frame into an overflow",
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun rejectsResizeOnAChannelNoStreamOwns(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "server.status" -> streamFrame(9u, RESIZE_KIND, resizePayload(80u, 24u))
                        else -> error("unexpected RPC ${request.methodName()}")
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val failure = assertFailsWith<SessionException> { withTimeout(1_000) { session.call("server.status") } }
                assertTrue(messagesOf(failure).contains("resize on unregistered channel 9"), messagesOf(failure))
            } finally {
                session.close()
            }
        }

    @Test
    fun rejectsAResizeOfTheWrongLength(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), ATTACH_RESULT) +
                                streamFrame(1u, RESIZE_KIND, byteArrayOf(0x50, 0x00, 0x18))
                        }

                        else -> {
                            error("unexpected RPC ${request.methodName()}")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val failure = attachAndExpectSessionFailure(session, "resize of 3 bytes")
                assertTrue(messagesOf(failure).contains("resize of 3 bytes"), messagesOf(failure))
            } finally {
                session.close()
            }
        }

    @Test
    fun ignoresStreamFramesOnTheRpcChannel(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "server.status" -> {
                            streamFrame(RPC_CHANNEL, RESIZE_KIND, resizePayload(80u, 24u)) +
                                streamFrame(RPC_CHANNEL, FOCUS_KIND, byteArrayOf(1)) +
                                streamFrame(RPC_CHANNEL, CLOSE_KIND, ByteArray(0)) +
                                channelZeroResult(request.requestId(), """{"pid":7}""")
                        }

                        else -> {
                            error("unexpected RPC ${request.methodName()}")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val status = withTimeout(1_000) { session.call("server.status") }
                assertEquals(
                    7,
                    status.jsonObject
                        .getValue("pid")
                        .jsonPrimitive.content
                        .toInt(),
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun ignoresViewerToCoreKindsOnAStreamChannel(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), ATTACH_RESULT) +
                                streamFrame(1u, AUTOMATIC_INPUT_KIND, byteArrayOf(1, 2, 3)) +
                                streamFrame(1u, UNKNOWN_KIND, byteArrayOf(4)) +
                                streamFrame(1u, DATA_KIND, "paint".encodeToByteArray())
                        }

                        else -> {
                            error("unexpected RPC ${request.methodName()}")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                assertContentEquals(
                    "paint".encodeToByteArray(),
                    stream.nextData(),
                    "an automatic-input frame or an unknown kind from Core is dropped, not routed",
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun refusesViewerFramesAfterTheChannelEnded(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), ATTACH_RESULT) +
                                streamFrame(1u, CLOSE_KIND, EXITED_REASON.encodeToByteArray())
                        }

                        else -> {
                            error("unexpected RPC ${request.methodName()}")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                assertIs<ChannelEvent.Closed>(withTimeout(1_000) { stream.receive() })
                assertFailsWith<SessionException> { stream.resize(80u.toUShort(), 24u.toUShort()) }
                assertFailsWith<SessionException> { stream.focus(gained = true) }
                assertFailsWith<SessionException> { stream.displayFacts(Display()) }
            } finally {
                session.close()
            }
        }
}

private suspend fun attachToScriptedCore(): Triple<HerdrSession, ChannelStream, ScriptedTransport> {
    val transport =
        ScriptedTransport { request, _ ->
            when (request.methodName()) {
                "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                "terminal.attach" -> channelZeroResult(request.requestId(), ATTACH_RESULT)
                else -> error("unexpected RPC ${request.methodName()}")
            }
        }
    val session = HerdrSession.connect(transport, framed = true)
    session.call("terminal.attach", attachParams())
    return Triple(session, assertNotNull(session.stream(1u)), transport)
}

private suspend fun ChannelStream.nextData(): ByteArray =
    withTimeout(1_000) {
        assertIs<ChannelEvent.Data>(receive()).bytes
    }

private const val ATTACH_RESULT =
    """{"automatic_input":true,"channel":1,"resize_notifications":false,"terminal":{}}"""
private const val OBSERVER_ATTACH_RESULT =
    """{"automatic_input":true,"channel":1,"resize_notifications":true,"terminal":{}}"""
private const val EXITED_REASON = """{"exit_code":0,"finished_ms":17,"reason":"exited","signal":null}"""

private fun resizePayload(
    cols: UInt,
    rows: UInt,
): ByteArray =
    byteArrayOf(
        (cols and 0xffu).toByte(),
        ((cols shr 8) and 0xffu).toByte(),
        (rows and 0xffu).toByte(),
        ((rows shr 8) and 0xffu).toByte(),
    )

private fun attachParams(resizeNotifications: Boolean = false): JsonObject =
    Json
        .parseToJsonElement(
            """{"cols":80,"rows":24,"terminal":"t1","resize_notifications":$resizeNotifications}""",
        ).jsonObject

private fun messagesOf(failure: Throwable): String =
    generateSequence(failure) { it.cause }
        .mapNotNull { it.message }
        .joinToString(" | ")

private suspend fun channelZeroResult(
    id: Long,
    result: String,
): ByteArray =
    BinaryFrameCodec().encode(
        BinaryFrame(
            0u,
            DATA_KIND.toUByte(),
            """{"jsonrpc":"2.0","id":$id,"result":$result}""".encodeToByteArray(),
        ),
    )

private fun streamFrame(
    channel: UInt,
    kind: Int,
    payload: ByteArray,
): ByteArray = BinaryFrameCodec().encode(BinaryFrame(channel, kind.toUByte(), payload))
