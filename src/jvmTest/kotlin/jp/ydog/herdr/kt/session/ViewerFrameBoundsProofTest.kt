package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.rpc.generated.Display
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class ViewerFrameBoundsProofTest {
    @Test
    fun viewerControlFramesUseTheAttachedChannelAndSpecifiedPayloads(): Unit =
        runBlocking {
            val (session, stream, transport) = viewerProofSession()
            try {
                stream.resize(0u, UShort.MAX_VALUE)
                stream.resize(0x1234u, 0xabcdu)
                stream.resize(UShort.MAX_VALUE, 0u)
                stream.focus(true)
                stream.focus(false)
                stream.displayFacts(Display())
                stream.displayFacts(
                    Display(
                        bg = OptionalNullable.Null,
                        cell = OptionalNullable.Value(listOf(8u, 16u)),
                        fg = OptionalNullable.Value("#123456"),
                    ),
                )
                assertFailsWith<IllegalArgumentException> {
                    stream.displayFacts(Display(cell = OptionalNullable.Value(listOf(8u))))
                }
                val frames = transport.framesSent().filter { it.channel == 7u }
                assertEquals(listOf(3, 3, 3, 4, 4, 5, 5), frames.map { it.kind.toInt() })
                assertContentEquals(byteArrayOf(0, 0, -1, -1), frames[0].payload)
                assertContentEquals(byteArrayOf(0x34, 0x12, 0xcd.toByte(), 0xab.toByte()), frames[1].payload)
                assertContentEquals(byteArrayOf(-1, -1, 0, 0), frames[2].payload)
                assertContentEquals(byteArrayOf(1), frames[3].payload)
                assertContentEquals(byteArrayOf(0), frames[4].payload)
                assertEquals(Json.parseToJsonElement("{}"), Json.parseToJsonElement(frames[5].payload.decodeToString()))
                assertEquals(
                    Json.parseToJsonElement("""{"bg":null,"cell":[8,16],"fg":"#123456"}"""),
                    Json.parseToJsonElement(frames[6].payload.decodeToString()),
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun inboundViewerOnlyFramesAreIgnoredAndValidObserverResizeIsDelivered(): Unit =
        runBlocking {
            val (session, stream, transport) = viewerProofSession()
            try {
                transport.respond(
                    proofFrame(7u, 4u, byteArrayOf(1)) +
                        proofFrame(7u, 5u, "{}".encodeToByteArray()) +
                        proofFrame(7u, 3u, byteArrayOf(0x34, 0x12, 0x78, 0x56)) +
                        proofFrame(7u, 0u, "paint".encodeToByteArray()),
                )
                val resize = assertIs<ChannelEvent.Resize>(withTimeout(1_000) { stream.receive() })
                assertEquals(0x1234u.toUShort(), resize.cols)
                assertEquals(0x5678u.toUShort(), resize.rows)
                val data = assertIs<ChannelEvent.Data>(withTimeout(1_000) { stream.receive() })
                assertContentEquals("paint".encodeToByteArray(), data.bytes)
            } finally {
                session.close()
            }
        }

    @Test
    fun inboundResizeWithShortPayloadFailsTheStream(): Unit =
        runBlocking {
            val (session, stream, transport) = viewerProofSession()
            try {
                transport.respond(proofFrame(7u, 3u, byteArrayOf(1, 2, 3)))
                assertFailsWith<SessionException> { withTimeout(1_000) { stream.receive() } }
            } finally {
                session.close()
            }
        }
}

private suspend fun viewerProofSession(): Triple<HerdrSession, ChannelStream, ScriptedTransport> {
    val transport =
        ScriptedTransport { request, _ ->
            when (request.methodName()) {
                "hello" -> {
                    plainResult(request.requestId(), helloResult(framed = true))
                }

                "terminal.attach" -> {
                    val result = """{"channel":7,"terminal":{},"resize_notifications":true,"automatic_input":true}"""
                    val reply = """{"jsonrpc":"2.0","id":${request.requestId()},"result":$result}"""
                    proofFrame(0u, 0u, reply.encodeToByteArray())
                }

                else -> {
                    error("unexpected request")
                }
            }
        }
    val session = HerdrSession.connect(transport, framed = true)
    session.call("terminal.attach", Json.parseToJsonElement("""{"cols":80,"rows":24,"terminal":"t1"}""").jsonObject)
    return Triple(session, assertNotNull(session.stream(7u)), transport)
}

private fun proofFrame(
    channel: UInt,
    kind: UByte,
    payload: ByteArray,
): ByteArray = BinaryFrameCodec().encode(BinaryFrame(channel, kind, payload))
