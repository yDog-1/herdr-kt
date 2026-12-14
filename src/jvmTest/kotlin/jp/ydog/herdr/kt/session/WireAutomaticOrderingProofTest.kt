package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class WireAutomaticOrderingProofTest {
    @Test
    fun capableStreamPreservesInterleavedInputOrder(): Unit = runBlocking { checkOrder(true) }

    @Test
    fun unconfirmedStreamPreservesInterleavedFallbackOrder(): Unit = runBlocking { checkOrder(false) }

    private suspend fun checkOrder(confirmed: Boolean) {
        val transport =
            ScriptedTransport { request, _ ->
                val id = request.requestId()
                when (request.methodName()) {
                    "hello" -> {
                        plainResult(id, helloResult(framed = true, features = listOf("automatic_input")))
                    }

                    "terminal.attach" -> {
                        val reply =
                            """{"jsonrpc":"2.0","id":$id,"result":{"channel":1,"automatic_input":$confirmed}}"""
                        BinaryFrameCodec().encode(BinaryFrame(0u, 0u, reply.encodeToByteArray()))
                    }

                    else -> {
                        error("unexpected request")
                    }
                }
            }
        val session = HerdrSession.connect(transport, framed = true)
        try {
            val params = Json.parseToJsonElement("""{"terminal":"t1","cols":80,"rows":24}""").jsonObject
            session.call("terminal.attach", params)
            val stream = assertNotNull(session.stream(1u))
            val first = byteArrayOf(0x1b, 0x00, 0xff.toByte())
            val keys = byteArrayOf(0x41, 0x0d)
            val last = byteArrayOf(0x1b, 0x5b, 0x52)
            stream.writeAutomaticInput(first)
            stream.write(keys)
            stream.writeAutomaticInput(last)
            val frames = transport.framesSent().filter { it.channel == 1u }
            assertEquals(listOf(if (confirmed) 6 else 0, 0, if (confirmed) 6 else 0), frames.map { it.kind.toInt() })
            assertContentEquals(first, frames[0].payload)
            assertContentEquals(keys, frames[1].payload)
            assertContentEquals(last, frames[2].payload)
        } finally {
            session.close()
        }
    }
}
