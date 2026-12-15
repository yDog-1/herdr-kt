package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull

private const val RPC_CHANNEL = 0u
private const val DATA_KIND = 0
private const val CLOSE_KIND = 2
private const val AUTOMATIC_INPUT_KIND = 6
private const val AUTOMATIC_INPUT_FEATURE = "automatic_input"

private const val CONFIRMED_ATTACH_RESULT =
    """{"automatic_input":true,"channel":1,"resize_notifications":false,"terminal":{}}"""
private const val UNCONFIRMED_ATTACH_RESULT =
    """{"automatic_input":false,"channel":1,"resize_notifications":false,"terminal":{}}"""
private const val UNTAGGED_ATTACH_RESULT =
    """{"channel":1,"resize_notifications":false,"terminal":{}}"""

/**
 * TERMINAL-02 capability negotiation for terminal-generated replies on an attach stream. The pinned
 * wire spec (`schema/README.md`, Core v0.1.23) requires `automatic_input` in `hello.features` and
 * `automatic_input: true` in the attach reply before kind 6 may be sent, and says absent or false
 * means DATA, the legacy behavior every Core accepts.
 */
class TerminalAutomaticInputTest {
    @Test
    fun sendsAutomaticInputAsKindSixWhenHelloAndAttachConfirm(): Unit =
        runBlocking {
            val (session, stream, transport) =
                attachToScriptedCore(listOf(AUTOMATIC_INPUT_FEATURE), CONFIRMED_ATTACH_RESULT)
            try {
                stream.writeAutomaticInput(COLOR_REPLY)
                val sent = transport.streamFrames()
                assertEquals(1, sent.size, "one reply, one frame")
                assertEquals(AUTOMATIC_INPUT_KIND, sent.single().kind.toInt())
                assertEquals(1u, sent.single().channel)
                assertContentEquals(COLOR_REPLY, sent.single().payload)
            } finally {
                session.close()
            }
        }

    @Test
    fun sendsNoFrameForEmptyAutomaticInput(): Unit =
        runBlocking {
            val (session, stream, transport) =
                attachToScriptedCore(listOf(AUTOMATIC_INPUT_FEATURE), CONFIRMED_ATTACH_RESULT)
            try {
                stream.writeAutomaticInput(byteArrayOf())
                assertEquals(emptyList(), transport.streamFrames().map { it.kind.toInt() to it.payload.size })
            } finally {
                session.close()
            }
        }

    @Test
    fun fallsBackToDataWhenHelloDoesNotAdvertiseTheFeature(): Unit =
        runBlocking {
            val (session, stream, transport) = attachToScriptedCore(emptyList(), CONFIRMED_ATTACH_RESULT)
            try {
                stream.writeAutomaticInput(COLOR_REPLY)
                assertFellBackToData(transport)
            } finally {
                session.close()
            }
        }

    @Test
    fun fallsBackToDataWhenTheAttachReplyDoesNotConfirm(): Unit =
        runBlocking {
            for (attachResult in listOf(UNCONFIRMED_ATTACH_RESULT, UNTAGGED_ATTACH_RESULT)) {
                val (session, stream, transport) =
                    attachToScriptedCore(listOf(AUTOMATIC_INPUT_FEATURE), attachResult)
                try {
                    stream.writeAutomaticInput(COLOR_REPLY)
                    assertFellBackToData(transport)
                } finally {
                    session.close()
                }
            }
        }

    @Test
    fun keepsOrdinaryInputAsDataOnACapableChannel(): Unit =
        runBlocking {
            val (session, stream, transport) =
                attachToScriptedCore(listOf(AUTOMATIC_INPUT_FEATURE), CONFIRMED_ATTACH_RESULT)
            try {
                val keys = "ls\r".encodeToByteArray()
                stream.write(keys)
                stream.write(byteArrayOf())
                val sent = transport.streamFrames()
                assertEquals(listOf(DATA_KIND, DATA_KIND), sent.map { it.kind.toInt() })
                assertContentEquals(keys, sent[0].payload)
                assertContentEquals(byteArrayOf(), sent[1].payload)
            } finally {
                session.close()
            }
        }

    @Test
    fun forwardsDuplicateAutomaticBytesUnchanged(): Unit =
        runBlocking {
            val (session, stream, transport) =
                attachToScriptedCore(listOf(AUTOMATIC_INPUT_FEATURE), CONFIRMED_ATTACH_RESULT)
            try {
                stream.writeAutomaticInput(COLOR_REPLY)
                stream.writeAutomaticInput(COLOR_REPLY)
                val sent = transport.streamFrames()
                assertEquals(2, sent.size, "the SDK must not deduplicate replies; Core drops what it drops")
                for (frame in sent) {
                    assertEquals(AUTOMATIC_INPUT_KIND, frame.kind.toInt())
                    assertContentEquals(COLOR_REPLY, frame.payload)
                }
            } finally {
                session.close()
            }
        }

    @Test
    fun refusesAutomaticInputAfterTheChannelEnded(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(
                                request.requestId(),
                                helloResult(framed = true, features = listOf(AUTOMATIC_INPUT_FEATURE)),
                            )
                        }

                        "terminal.attach" -> {
                            channelZeroResult(request.requestId(), CONFIRMED_ATTACH_RESULT) +
                                streamFrame(1u, CLOSE_KIND, ByteArray(0))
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
                assertFailsWith<SessionException> { stream.writeAutomaticInput(COLOR_REPLY) }
                assertFailsWith<SessionException> { stream.writeAutomaticInput(byteArrayOf()) }
            } finally {
                session.close()
            }
        }
}

private val COLOR_REPLY = "\u001b]11;rgb:1111/2222/3333\u0007".encodeToByteArray()

private suspend fun attachToScriptedCore(
    features: List<String>,
    attachResult: String,
): Triple<HerdrSession, ChannelStream, ScriptedTransport> {
    val transport =
        ScriptedTransport { request, _ ->
            when (request.methodName()) {
                "hello" -> plainResult(request.requestId(), helloResult(framed = true, features = features))
                "terminal.attach" -> channelZeroResult(request.requestId(), attachResult)
                else -> error("unexpected RPC ${request.methodName()}")
            }
        }
    val session = HerdrSession.connect(transport, framed = true)
    session.call("terminal.attach", attachParams())
    return Triple(session, assertNotNull(session.stream(1u)), transport)
}

private fun ScriptedTransport.streamFrames(): List<BinaryFrame> = framesSent().filter { it.channel != RPC_CHANNEL }

private fun assertFellBackToData(transport: ScriptedTransport) {
    val sent = transport.streamFrames()
    assertEquals(1, sent.size, "the legacy path sends one DATA frame")
    assertEquals(DATA_KIND, sent.single().kind.toInt(), "an unconfirmed path must not send kind 6")
    assertEquals(1u, sent.single().channel)
    assertContentEquals(COLOR_REPLY, sent.single().payload, "the fallback keeps the bytes")
}

private fun attachParams(): JsonObject = Json.parseToJsonElement("""{"cols":80,"rows":24,"terminal":"t1"}""").jsonObject

private suspend fun channelZeroResult(
    id: Long,
    result: String,
): ByteArray =
    streamFrame(
        RPC_CHANNEL,
        DATA_KIND,
        """{"jsonrpc":"2.0","id":$id,"result":$result}""".encodeToByteArray(),
    )

private fun streamFrame(
    channel: UInt,
    kind: Int,
    payload: ByteArray,
): ByteArray = BinaryFrameCodec().encode(BinaryFrame(channel, kind.toUByte(), payload))
