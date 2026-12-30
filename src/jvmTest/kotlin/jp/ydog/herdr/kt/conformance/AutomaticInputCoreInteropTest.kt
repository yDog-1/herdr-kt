package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AutomaticInputCoreInteropTest {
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
