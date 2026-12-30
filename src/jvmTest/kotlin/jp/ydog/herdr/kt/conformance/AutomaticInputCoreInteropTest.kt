package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.readTextUntil
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AutomaticInputCoreInteropTest {
    @Test
    fun fallbackDataReachesRawTerminalOnceWithHelloFeatureMasked(): Unit =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val transport = RecordingWrites(MaskAutomaticInputInHello(core.connectTransport()))
                val session = HerdrSession.connect(transport, framed = true)
                var address: String? = null
                try {
                    val features = session.hello.getValue("features").jsonArray
                    assertFalse(features.any { it.jsonPrimitive.content == "automatic_input" })
                    val script =
                        """
                        import os, sys, tty
                        tty.setraw(0)
                        os.write(1, b'|READY|')
                        for turn in (1, 2):
                            data = sys.stdin.buffer.readline()
                            os.write(1, f'|{turn}:{data.hex()}|'.encode())
                        sys.stdin.buffer.read(1)
                        """.trimIndent()
                    address =
                        TerminalRunRpc.run(session, argv = Optional.Value(listOf("python3", "-c", script))).address
                    val attached = TerminalAttachRpc.attach(session, 80u, 24u, address)
                    assertTrue(attached.automaticInput, "the typed attach reply is untouched")
                    val stream = assertNotNull(session.stream(attached.channel))
                    stream.readTextUntil("|READY|")

                    val channelHex = ByteArray(4) { (attached.channel shr (it * 8)).toByte() }.toHexString()
                    val start = transport.byteCount
                    stream.writeAutomaticInput(byteArrayOf(0x1b, 0x5b, 0x30, 0x6e, 0x00, 0xff.toByte()))
                    stream.writeAutomaticInput(byteArrayOf())
                    stream.write(byteArrayOf(0x0a))
                    assertEquals(
                        channelHex + "00060000001b5b306e00ff" + channelHex + "00010000000a",
                        transport.hexFrom(start),
                        "one fallback DATA frame and one DATA delimiter, with no kind 6 or empty frame",
                    )
                    // Read through a delimiter, not just the expected payload length: a duplicate before the
                    // delimiter changes the child's report. A second turn checks for bytes left over after it.
                    stream.readTextUntil("|1:1b5b306e00ff0a|")
                    stream.write("ok\n".encodeToByteArray())
                    stream.readTextUntil("|2:6f6b0a|")
                } finally {
                    address?.let { runCatching { TerminalKillRpc.kill(session, it) } }
                    session.close()
                }
            }
        }

    @Test
    fun confirmedAutomaticInputReachesRawTerminalUnchanged(): Unit =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val transport = RecordingWrites(LocalProcessTransport.start(core.transportConfig()))
                val session = HerdrSession.connect(transport, framed = true)
                var address: String? = null
                try {
                    assertTrue(
                        session.hello.getValue("features").jsonArray.any {
                            it.jsonPrimitive.content == "automatic_input"
                        },
                    )
                    val script =
                        """
                        import os, tty
                        tty.setraw(0)
                        os.write(1, b'|READY|')
                        data = b''
                        while len(data) < 18:
                            data += os.read(0, 18 - len(data))
                        os.write(1, b'|BYTES:' + data.hex().encode() + b'|')
                        os.read(0, 1)
                        """.trimIndent()
                    address =
                        TerminalRunRpc.run(session, argv = Optional.Value(listOf("python3", "-c", script))).address
                    val attached = TerminalAttachRpc.attach(session, 80u, 24u, address)
                    assertTrue(attached.automaticInput)
                    val stream = assertNotNull(session.stream(attached.channel))

                    suspend fun awaitMarker(marker: String) {
                        withTimeout(10_000) {
                            val output = StringBuilder()
                            while (!output.contains(marker)) {
                                when (val event = stream.receive()) {
                                    is ChannelEvent.Data -> output.append(event.bytes.decodeToString())
                                    is ChannelEvent.Resize -> Unit
                                    is ChannelEvent.Closed -> error("terminal closed before $marker: ${event.reason}")
                                }
                            }
                        }
                    }
                    awaitMarker("|READY|")
                    val start = transport.byteCount
                    stream.writeAutomaticInput(byteArrayOf(0x1b))
                    stream.writeAutomaticInput("[48;24;80t".encodeToByteArray())
                    stream.write("x".encodeToByteArray())
                    stream.writeAutomaticInput(byteArrayOf())
                    stream.writeAutomaticInput(byteArrayOf(0x1b, 0x5b, 0x30, 0x6e, 0x00, 0xff.toByte()))
                    val outgoing = transport.hexFrom(start)
                    awaitMarker("|BYTES:1b5b34383b32343b383074781b5b306e00ff|")

                    val channelHex =
                        ByteBuffer
                            .allocate(Int.SIZE_BYTES)
                            .order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(attached.channel.toInt())
                            .array()
                            .toHexString()
                    assertEquals(
                        channelHex + "06010000001b" +
                            channelHex + "060a0000005b34383b32343b383074" +
                            channelHex + "000100000078" +
                            channelHex + "06060000001b5b306e00ff",
                        outgoing,
                        "SDK-to-Core attach frames (channel, kind, length, payload)",
                    )
                } finally {
                    address?.let { runCatching { TerminalKillRpc.kill(session, it) } }
                    session.close()
                }
            }
        }
}

// Pinned local Core always advertises this feature. Alter only its first JSON line as seen by the SDK;
// all subsequent bytes in both directions (including the attach reply) go through unmodified.
private class MaskAutomaticInputInHello(
    private val delegate: ByteStreamTransport,
) : ByteStreamTransport by delegate {
    private var hello: ByteArray? = null
    private var served = 0

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (length == 0) return 0
        val reply = hello ?: readMaskedHello().also { hello = it }
        return if (served == reply.size) {
            delegate.read(destination, offset, length)
        } else {
            val count = minOf(length, reply.size - served)
            reply.copyInto(destination, offset, served, served + count)
            served += count
            count
        }
    }

    private suspend fun readMaskedHello(): ByteArray {
        val line = ByteArrayOutputStream()
        val byte = ByteArray(1)
        do {
            check(delegate.read(byte, 0, byte.size) == 1) { "Core closed before completing hello" }
            line.write(byte[0].toInt())
        } while (byte[0] != 0x0a.toByte())
        val reply = Json.parseToJsonElement(line.toByteArray().decodeToString()).jsonObject
        val result = reply.getValue("result").jsonObject
        val features = result.getValue("features").jsonArray
        val filtered = features.filterNot { it.jsonPrimitive.content == "automatic_input" }
        assertEquals(features.size - 1, filtered.size, "pinned Core's real hello advertises automatic_input")
        val masked = JsonObject(reply + ("result" to JsonObject(result + ("features" to JsonArray(filtered)))))
        return "$masked\n".encodeToByteArray()
    }
}

internal class RecordingWrites(
    private val delegate: ByteStreamTransport,
) : ByteStreamTransport by delegate {
    private val written = ByteArrayOutputStream()

    val byteCount: Int
        get() = written.size()

    fun hexFrom(offset: Int): String = written.toByteArray().toHexString(startIndex = offset)

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val count = delegate.write(source, offset, length)
        written.write(source, offset, count)
        return count
    }
}
