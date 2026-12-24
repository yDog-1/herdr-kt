package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import kotlinx.coroutines.async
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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val DATA_KIND = 0
private const val CLOSE_KIND = 2

/**
 * CHANNEL-01: the session routes logical channel frames, keeps the first paint that arrives with
 * the attach reply, and ends a channel when either side closes it.
 */
class ChannelRoutingTest {
    @Test
    fun keepsTheFirstPaintThatArrivesWithTheAttachReply(): Unit =
        runBlocking {
            val paint = "first-paint".encodeToByteArray()
            val output = "program-output".encodeToByteArray()
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), ATTACH_RESULT) +
                                streamFrame(1u, DATA_KIND, paint) +
                                streamFrame(1u, DATA_KIND, output)
                        }

                        else -> {
                            error("unexpected RPC $method")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val attached = session.call("terminal.attach", attachParams()).jsonObject
                val channel = attached.channel()
                val stream = assertNotNull(session.stream(channel), "attach must register channel $channel")
                val first = withTimeout(1_000) { stream.receive() }
                val second = withTimeout(1_000) { stream.receive() }
                assertIs<ChannelEvent.Data>(first)
                assertIs<ChannelEvent.Data>(second)
                assertContentEquals(paint, first.bytes)
                assertContentEquals(output, second.bytes)
            } finally {
                session.close()
            }
        }

    @Test
    fun routesEachChannelToItsOwnStreamAndLeavesChannelZeroWorking(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(
                                request.requestId(),
                                """{"channel":${request.terminalChannel()}}""",
                            )
                        }

                        "server.status" -> {
                            channelZeroResult(request.requestId(), """{"pid":7}""") +
                                streamFrame(2u, DATA_KIND, "two".encodeToByteArray())
                        }

                        else -> {
                            error("unexpected RPC $method")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams(terminal = "t1"))
                session.call("terminal.attach", attachParams(terminal = "t2"))
                val first = assertNotNull(session.stream(1u))
                val second = assertNotNull(session.stream(2u))

                transport.respond(
                    streamFrame(1u, DATA_KIND, "one".encodeToByteArray()) +
                        streamFrame(2u, DATA_KIND, "two".encodeToByteArray()),
                )
                assertContentEquals("one".encodeToByteArray(), first.nextData())
                assertContentEquals("two".encodeToByteArray(), second.nextData())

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
    fun endsTheStreamWithTheReasonCoreSent(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), ATTACH_RESULT) +
                                streamFrame(1u, DATA_KIND, "last".encodeToByteArray()) +
                                streamFrame(1u, CLOSE_KIND, EXITED_REASON.encodeToByteArray())
                        }

                        else -> {
                            error("unexpected RPC $method")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                assertContentEquals("last".encodeToByteArray(), stream.nextData())
                val closed = assertIs<ChannelEvent.Closed>(withTimeout(1_000) { stream.receive() })
                val reason = assertNotNull(closed.reason, "Core's close reason must reach the caller")
                assertEquals("exited", reason.reason)
                assertEquals(0, reason.exitCode)
                assertNull(reason.signal)
                val again = assertIs<ChannelEvent.Closed>(withTimeout(1_000) { stream.receive() })
                assertEquals("exited", again.reason?.reason)
            } finally {
                session.close()
            }
        }

    @Test
    fun detachSendsAnEmptyCloseAndWaitsForTheCoreToAnswer(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "terminal.attach" -> channelZeroResult(request.requestId(), ATTACH_RESULT)
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                val detach = async { stream.close() }
                val sent =
                    withTimeout(1_000) {
                        transport.awaitSentFrame { frame -> frame.kind == CLOSE_KIND.toUByte() }
                    }
                assertEquals(1u, sent.channel)
                assertEquals(CLOSE_KIND.toUByte(), sent.kind)
                assertContentEquals(ByteArray(0), sent.payload, "a viewer detach carries an empty CLOSE")
                assertFalse(detach.isCompleted, "detach completes only after Core answers")

                transport.respond(streamFrame(1u, CLOSE_KIND, ByteArray(0)))
                withTimeout(1_000) { detach.await() }
                val closed = assertIs<ChannelEvent.Closed>(withTimeout(1_000) { stream.receive() })
                assertNull(closed.reason, "a detach the viewer asked for has no Core reason")
            } finally {
                session.close()
            }
        }

    @Test
    fun detachDeadlineAlsoBoundsTheCloseFrameWrite(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "terminal.attach" -> channelZeroResult(request.requestId(), ATTACH_RESULT)
                        else -> error("unexpected RPC $method")
                    }
                }
            val limits = SessionLimits(requestTimeoutMillis = 500)
            val session = HerdrSession.connect(transport, framed = true, limits = limits)
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                transport.holdNextWrite()
                val detach = async { runCatching { stream.close() } }
                withTimeout(2_000) {
                    transport.awaitWriteHeld()
                    assertIs<SessionException>(detach.await().exceptionOrNull())
                    assertTrue(session.isClosed, "an interrupted wire write cannot preserve framing")
                }
            } finally {
                transport.releaseHeldWrite()
                session.close()
            }
        }

    @Test
    fun writesInputBytesAsDataOnTheChannel(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "terminal.attach" -> channelZeroResult(request.requestId(), ATTACH_RESULT)
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                stream.write("ls\n".encodeToByteArray())
                val sent = withTimeout(1_000) { transport.awaitSentFrame { frame -> frame.channel == 1u } }
                assertEquals(1u, sent.channel)
                assertEquals(DATA_KIND.toUByte(), sent.kind)
                assertContentEquals("ls\n".encodeToByteArray(), sent.payload)
            } finally {
                session.close()
            }
        }

    @Test
    fun rejectsDataOnAChannelNoStreamOwns(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "server.status" -> streamFrame(9u, DATA_KIND, "stray".encodeToByteArray())
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val failure = assertFailsWith<SessionException> { withTimeout(1_000) { session.call("server.status") } }
                assertTrue(messagesOf(failure).contains("unregistered channel 9"), messagesOf(failure))
            } finally {
                session.close()
            }
        }

    @Test
    fun failsOpenStreamsWhenTheSessionCloses(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "terminal.attach" -> channelZeroResult(request.requestId(), ATTACH_RESULT)
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            session.call("terminal.attach", attachParams())
            val stream = assertNotNull(session.stream(1u))
            session.close()
            assertFailsWith<SessionException> { withTimeout(1_000) { stream.receive() } }
            assertFailsWith<SessionException> { withTimeout(1_000) { stream.close() } }
        }

    @Test
    fun keepsEverySmallFrameThatArrivesInOneRead(): Unit =
        runBlocking {
            val burst = 200
            val frames =
                (1..burst)
                    .map { streamFrame(1u, DATA_KIND, "x".encodeToByteArray()) }
                    .reduce { all, next -> all + next }
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "terminal.attach" -> channelZeroResult(request.requestId(), ATTACH_RESULT) + frames
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                val received = StringBuilder()
                repeat(burst) { received.append(stream.nextData().decodeToString()) }
                assertEquals("x".repeat(burst), received.toString(), "a fast reader must lose no bytes")
            } finally {
                session.close()
            }
        }

    @Test
    fun endsAStreamThatOutgrowsItsBuffer(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), ATTACH_RESULT)
                        }

                        "server.status" -> {
                            streamFrame(1u, DATA_KIND, "def".encodeToByteArray()) +
                                streamFrame(1u, DATA_KIND, "ghi".encodeToByteArray()) +
                                channelZeroResult(request.requestId(), """{"pid":7}""")
                        }

                        else -> {
                            error("unexpected RPC $method")
                        }
                    }
                }
            val session =
                HerdrSession.connect(transport, framed = true, limits = SessionLimits(maxBufferedStreamBytes = 4))
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                transport.respond(streamFrame(1u, DATA_KIND, "abc".encodeToByteArray()))
                assertContentEquals("abc".encodeToByteArray(), stream.nextData(), "one frame is always accepted")
                // The status reply carries both DATA frames, so waiting for it keeps this caller from
                // draining the queue between them and makes the overflow decide the outcome.
                withTimeout(1_000) { session.call("server.status") }
                val failure = assertFailsWith<SessionException> { withTimeout(1_000) { stream.receive() } }
                assertTrue(messagesOf(failure).contains("4-byte buffer"), messagesOf(failure))
                assertEquals(3, stream.bufferedByteCount, "the accepted frame stays queued behind the failure")
                session.close()
                val afterShutdown = assertFailsWith<SessionException> { withTimeout(1_000) { stream.receive() } }
                assertTrue(messagesOf(afterShutdown).contains("4-byte buffer"), messagesOf(afterShutdown))
                assertTrue(messagesOf(assertFailsWith<SessionException> { stream.close() }).contains("4-byte buffer"))
            } finally {
                session.close()
            }
        }

    @Test
    fun rejectsACloseOnAChannelNoStreamOwns(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "server.status" -> streamFrame(9u, CLOSE_KIND, ByteArray(0))
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val failure = assertFailsWith<SessionException> { withTimeout(1_000) { session.call("server.status") } }
                assertTrue(messagesOf(failure).contains("closed unregistered channel 9"), messagesOf(failure))
            } finally {
                session.close()
            }
        }

    @Test
    fun rejectsAnUnreadableClosePayload(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), ATTACH_RESULT) +
                                streamFrame(1u, CLOSE_KIND, "not json".encodeToByteArray())
                        }

                        else -> {
                            error("unexpected RPC $method")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val failure = attachAndExpectSessionFailure(session, "unreadable close reason")
                assertTrue(messagesOf(failure).contains("unreadable close reason"), messagesOf(failure))
            } finally {
                session.close()
            }
        }

    @Test
    fun ignoresDataThatArrivesAfterCoreClosedTheChannel(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), ATTACH_RESULT) +
                                streamFrame(1u, CLOSE_KIND, EXITED_REASON.encodeToByteArray()) +
                                streamFrame(1u, DATA_KIND, "late".encodeToByteArray())
                        }

                        "server.status" -> {
                            channelZeroResult(request.requestId(), """{"pid":7}""")
                        }

                        else -> {
                            error("unexpected RPC $method")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                val closed = assertIs<ChannelEvent.Closed>(withTimeout(1_000) { stream.receive() })
                assertEquals("exited", closed.reason?.reason)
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
    fun rejectsACoreReplyThatReusesAChannelNumber(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> plainResult(request.requestId(), helloResult(framed = true))
                        "terminal.attach" -> channelZeroResult(request.requestId(), ATTACH_RESULT)
                        else -> error("unexpected RPC $method")
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams(terminal = "t1"))
                val failure =
                    assertFailsWith<SessionException> {
                        withTimeout(1_000) { session.call("terminal.attach", attachParams(terminal = "t2")) }
                    }
                assertTrue(messagesOf(failure).contains("reused channel 1"), messagesOf(failure))
            } finally {
                session.close()
            }
        }

    @Test
    fun ignoresACloseOnTheRpcChannel(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "server.status" -> {
                            streamFrame(0u, CLOSE_KIND, ByteArray(0)) +
                                channelZeroResult(request.requestId(), """{"pid":7}""")
                        }

                        else -> {
                            error("unexpected RPC $method")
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
    fun rejectsAWriteAfterTheChannelEnded(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), ATTACH_RESULT) +
                                streamFrame(1u, CLOSE_KIND, EXITED_REASON.encodeToByteArray())
                        }

                        else -> {
                            error("unexpected RPC $method")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                session.call("terminal.attach", attachParams())
                val stream = assertNotNull(session.stream(1u))
                assertIs<ChannelEvent.Closed>(withTimeout(1_000) { stream.receive() })
                assertFailsWith<SessionException> { stream.write("ls\n".encodeToByteArray()) }
            } finally {
                session.close()
            }
        }
}

private suspend fun ChannelStream.nextData(): ByteArray =
    withTimeout(1_000) {
        assertIs<ChannelEvent.Data>(receive()).bytes
    }

private const val ATTACH_RESULT = """{"automatic_input":true,"channel":1,"resize_notifications":false,"terminal":{}}"""
private const val EXITED_REASON = """{"exit_code":0,"finished_ms":17,"reason":"exited","signal":null}"""

private fun JsonObject.channel(): UInt =
    getValue("channel")
        .jsonPrimitive
        .content
        .toUInt()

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

private fun messagesOf(failure: Throwable): String =
    generateSequence(failure) { it.cause }
        .mapNotNull { it.message }
        .joinToString(" | ")

private fun channelZeroResult(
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
