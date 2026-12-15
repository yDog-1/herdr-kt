package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.PinnedCoreAttach
import jp.ydog.herdr.kt.session.nextEvent
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreActiveAttachFallbackTest {
    @Test
    fun activeAttachFitsFirstPaintWithoutSizeControl(): Unit =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val wire = AttachWire(LocalProcessTransport.start(core.transportConfig()))
                val session = HerdrSession.connect(wire, framed = true)
                var address: String? = null
                try {
                    val features =
                        session.hello
                            .getValue("features")
                            .jsonArray
                            .map { it.jsonPrimitive.content }
                    assertTrue("resize_notifications" in features)
                    assertFalse("size_control" in features)
                    val marker = "left-" + "x".repeat(82) + "-right"
                    val command = "printf '$marker\\033]2;attach-ready\\007'; IFS= read -r line"
                    address = PinnedCoreAttach.run(session, command)
                    withTimeout(10_000) {
                        while (TerminalGetRpc.get(session, address).title != Optional.Value("attach-ready")) delay(25)
                    }

                    val leader = TerminalAttachRpc.attach(session, 80u, 24u, address)
                    assertIs<ChannelEvent.Data>(assertNotNull(session.stream(leader.channel)).nextEvent())

                    wire.startRecording()
                    val resumed = TerminalAttachRpc.attach(session, 120u, 40u, address, resumed = Optional.Value(true))
                    assertEquals(80u.toUShort() to 24u.toUShort(), resumed.terminal.cols to resumed.terminal.rows)
                    val resumedStream = assertNotNull(session.stream(resumed.channel))
                    val resumedPaint = assertIs<ChannelEvent.Data>(resumedStream.nextEvent()).bytes
                    val wrapped = resumedPaint.decodeToString()
                    assertTrue(marker.take(80) in wrapped && marker.drop(80) in wrapped, "both halves survive wrapping")
                    assertFalse(marker in wrapped, "the marker wraps on the old grid")
                    resumedStream.close()
                    assertIs<ChannelEvent.Closed>(resumedStream.nextEvent())

                    val active = TerminalAttachRpc.attach(session, 120u, 40u, address, resumed = Optional.Value(false))
                    val activeStream = assertNotNull(session.stream(active.channel))
                    val activePaint = assertIs<ChannelEvent.Data>(activeStream.nextEvent()).bytes
                    assertTrue(marker in activePaint.decodeToString(), "the first paint contains the unwrapped marker")
                    assertFalse(active.resizeNotifications, "active attach needs no grid announcements")
                    assertEquals(120u.toUShort() to 40u.toUShort(), active.terminal.cols to active.terminal.rows)

                    val (resumedRequest, activeRequest) = wire.attachRequests().also { assertEquals(2, it.size) }
                    assertWireAttach(wire, resumedRequest, address, resumed.channel, resumed = true, resumedPaint)
                    assertWireAttach(wire, activeRequest, address, active.channel, resumed = false, activePaint)
                } finally {
                    address?.let { runCatching { TerminalKillRpc.kill(session, it) } }
                    session.close()
                }
            }
        }

    private fun assertWireAttach(
        wire: AttachWire,
        request: JsonObject,
        address: String,
        channel: UInt,
        resumed: Boolean,
        sdkPaint: ByteArray,
    ) {
        val params = Json.parseToJsonElement("""{"terminal":"$address","cols":120,"rows":40,"resumed":$resumed}""")
        assertEquals(params, request["params"])

        val received = wire.received()
        val id = request.getValue("id")
        val replyAt = received.indexOfFirst { it.channel == 0u && it.kind == 0 && it.json()["id"] == id }
        val streamAt = received.indexOfFirst { it.channel == channel }
        assertTrue(replyAt >= 0 && replyAt < streamAt, "the matching attach reply precedes the first stream frame")
        val reply = received[replyAt].json().getValue("result").jsonObject
        assertEquals(Json.parseToJsonElement("$channel"), reply["channel"])
        assertEquals(Json.parseToJsonElement("false"), reply["resize_notifications"])
        assertFalse("size_control" in reply)
        val paint = received[streamAt]
        assertEquals(0, paint.kind, "the first stream frame is DATA")
        assertTrue(paint.payload.decodeToString().startsWith("\u0018\u001b[!p"), "the DATA frame is first paint")
        assertContentEquals(paint.payload, sdkPaint)
    }
}

private class AttachWire(
    private val delegate: ByteStreamTransport,
) : ByteStreamTransport by delegate {
    private val input = ByteArrayOutputStream()
    private val output = ByteArrayOutputStream()

    @Volatile
    private var recording = false

    fun startRecording() {
        recording = true
    }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int =
        delegate.read(destination, offset, length).also { count ->
            if (recording && count > 0) input.write(destination, offset, count)
        }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int =
        delegate.write(source, offset, length).also { count ->
            if (recording && count > 0) output.write(source, offset, count)
        }

    fun received(): List<AttachFrame> = frames(input)

    fun attachRequests(): List<JsonObject> =
        frames(output)
            .filter { it.channel == 0u && it.kind == 0 }
            .map { it.json() }
            .filter { it["method"]?.jsonPrimitive?.content == "terminal.attach" }

    private fun frames(bytes: ByteArrayOutputStream): List<AttachFrame> =
        buildList {
            val buffer = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
            while (buffer.remaining() >= 9) {
                val channel = buffer.int.toUInt()
                val kind = buffer.get().toInt() and 0xff
                val length = buffer.int
                if (length > buffer.remaining()) break
                add(AttachFrame(channel, kind, ByteArray(length).also { buffer.get(it) }))
            }
        }
}

private data class AttachFrame(
    val channel: UInt,
    val kind: Int,
    val payload: ByteArray,
) {
    fun json(): JsonObject = Json.parseToJsonElement(payload.decodeToString()).jsonObject
}
