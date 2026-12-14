package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreOfficialInputProofTest {
    @Test
    fun attachReplyPrecedesTheInitialGridAndPaint(): Unit =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val transport = InputRecordingTransport(LocalProcessTransport.start(core.transportConfig()))
                val session = HerdrSession.connect(transport, framed = true)
                var address: String? = null
                try {
                    address = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "60"))).address
                    val leader = TerminalAttachRpc.attach(session, 80u, 24u, address)
                    val leaderStream = assertNotNull(session.stream(leader.channel))
                    withTimeout(10_000) { assertIs<ChannelEvent.Data>(leaderStream.receive()) }
                    transport.record()
                    val attached =
                        TerminalAttachRpc.attach(
                            session,
                            80u,
                            24u,
                            address,
                            observe = Optional.Value(true),
                            resizeNotifications = Optional.Value(true),
                        )
                    assertTrue(attached.resizeNotifications)
                    val stream = assertNotNull(session.stream(attached.channel))
                    withTimeout(10_000) {
                        val grid = assertIs<ChannelEvent.Resize>(stream.receive())
                        assertEquals(80u.toUShort(), grid.cols)
                        assertEquals(24u.toUShort(), grid.rows)
                        assertIs<ChannelEvent.Data>(stream.receive())
                    }
                    val frames = BinaryFrameCodec().feed(transport.incoming())
                    val reply =
                        frames.indexOfFirst { frame ->
                            if (frame.channel != 0u || frame.kind.toInt() != 0) {
                                false
                            } else {
                                val message = Json.parseToJsonElement(frame.payload.decodeToString()).jsonObject
                                message["result"]
                                    ?.jsonObject
                                    ?.get("channel")
                                    ?.jsonPrimitive
                                    ?.content == attached.channel.toString()
                            }
                        }
                    val grid = frames.indexOfFirst { it.channel == attached.channel && it.kind.toInt() == 3 }
                    val paint = frames.indexOfFirst { it.channel == attached.channel && it.kind.toInt() == 0 }
                    assertTrue(reply >= 0, "attach reply not recorded")
                    assertTrue(grid > reply, "grid $grid did not follow attach reply $reply")
                    assertTrue(paint > grid, "paint $paint did not follow grid $grid")
                } finally {
                    address?.let { runCatching { TerminalKillRpc.kill(session, it) } }
                    session.close()
                }
            }
        }

    @Test
    fun firstPaintPreservesAnIncompleteUtf8CharacterAcrossLiveOutput(): Unit =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                var address: String? = null
                try {
                    val script =
                        """
                        import os, tty
                        tty.setraw(0)
                        os.write(1, b'|BEFORE|A \xe4')
                        os.read(0, 1)
                        os.write(1, b'\xb8\x8a B|AFTER|')
                        os.read(0, 1)
                        """.trimIndent()
                    address =
                        TerminalRunRpc.run(session, argv = Optional.Value(listOf("python3", "-c", script))).address
                    withTimeout(10_000) {
                        while (!TerminalReadRpc.read(session, address).text.contains("|BEFORE|")) {
                            kotlinx.coroutines.yield()
                        }
                    }
                    val attached = TerminalAttachRpc.attach(session, 80u, 24u, address)
                    val stream = assertNotNull(session.stream(attached.channel))
                    val output = ByteArrayOutputStream()

                    suspend fun readUntil(marker: String) {
                        withTimeout(10_000) {
                            while (!output.toString(Charsets.ISO_8859_1.name()).contains(marker)) {
                                when (val event = stream.receive()) {
                                    is ChannelEvent.Data -> output.write(event.bytes)
                                    is ChannelEvent.Resize -> Unit
                                    is ChannelEvent.Closed -> error("terminal closed: ${event.reason}")
                                }
                            }
                        }
                    }

                    readUntil("|BEFORE|")
                    stream.write(byteArrayOf(1))
                    readUntil("|AFTER|")
                    val bytes = output.toByteArray()
                    assertTrue(
                        bytes.toList().windowed(5).any {
                            it == byteArrayOf(0xe4.toByte(), 0xb8.toByte(), 0x8a.toByte(), 32, 66).toList()
                        },
                        bytes.joinToString(" ") { "%02x".format(it.toInt() and 255) },
                    )
                } finally {
                    address?.let { runCatching { TerminalKillRpc.kill(session, it) } }
                    session.close()
                }
            }
        }

    @Test
    fun typedEscapeSequencesReachTheRawTerminalUnchanged(): Unit =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                var address: String? = null
                try {
                    val script =
                        """
                        import os, tty
                        tty.setraw(0)
                        os.write(1, b'|READY|')
                        data = b''
                        while len(data) < 37:
                            data += os.read(0, 37 - len(data))
                        os.write(1, b'|BYTES:' + data.hex().encode() + b'|')
                        os.read(0, 1)
                        """.trimIndent()
                    address =
                        TerminalRunRpc.run(session, argv = Optional.Value(listOf("python3", "-c", script))).address
                    val attached = TerminalAttachRpc.attach(session, 80u, 24u, address)
                    val stream = assertNotNull(session.stream(attached.channel))

                    suspend fun receiveUntil(done: (String) -> Boolean): String =
                        withTimeout(10_000) {
                            val text = StringBuilder()
                            while (!done(text.toString())) {
                                when (val event = stream.receive()) {
                                    is ChannelEvent.Data -> text.append(event.bytes.decodeToString())
                                    is ChannelEvent.Resize -> Unit
                                    is ChannelEvent.Closed -> error("terminal closed: ${event.reason}")
                                }
                            }
                            text.toString()
                        }

                    receiveUntil { it.contains("|READY|") }
                    stream.write("\u001b[65;30;97;1;0;1_".encodeToByteArray())
                    stream.write("\u001b[200~a\rb\u001b[201~".encodeToByteArray())
                    stream.write("\u001b[97u".encodeToByteArray())
                    val output = receiveUntil { Regex("\\|BYTES:[0-9a-f]+\\|").containsMatchIn(it) }
                    val bytes = Regex("\\|BYTES:([0-9a-f]+)\\|").find(output)!!.groupValues[1]
                    assertEquals("1b5b36353b33303b39373b313b303b315f1b5b3230307e610d621b5b3230317e1b5b393775", bytes)
                } finally {
                    address?.let { runCatching { TerminalKillRpc.kill(session, it) } }
                    session.close()
                }
            }
        }

    @Test
    fun fragmentedAutomaticRepliesAndTypedInputReachTerminalInOrder(): Unit =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                var address: String? = null
                try {
                    val script =
                        """
                        import os, tty
                        tty.setraw(0)
                        os.write(1, b'|READY|')
                        data = b''
                        while len(data) < 15:
                            data += os.read(0, 15 - len(data))
                        os.write(1, b'|BYTES:' + data.hex().encode() + b'|')
                        os.read(0, 1)
                        """.trimIndent()
                    address =
                        TerminalRunRpc.run(session, argv = Optional.Value(listOf("python3", "-c", script))).address
                    val attached = TerminalAttachRpc.attach(session, 80u, 24u, address)
                    assertTrue(attached.automaticInput)
                    val stream = assertNotNull(session.stream(attached.channel))

                    suspend fun awaitOutput(done: (String) -> Boolean): String =
                        withTimeout(10_000) {
                            val output = StringBuilder()
                            while (!done(output.toString())) {
                                when (val event = stream.receive()) {
                                    is ChannelEvent.Data -> output.append(event.bytes.decodeToString())
                                    is ChannelEvent.Resize -> Unit
                                    is ChannelEvent.Closed -> error("terminal closed: ${event.reason}")
                                }
                            }
                            output.toString()
                        }

                    awaitOutput { it.contains("|READY|") }
                    stream.writeAutomaticInput("\u001b_Gi=31;".encodeToByteArray())
                    stream.writeAutomaticInput("OK\u001b\\".encodeToByteArray())
                    stream.write("hi!".encodeToByteArray())
                    val output = awaitOutput { Regex("\\|BYTES:[0-9a-f]+\\|").containsMatchIn(it) }
                    val bytes = Regex("\\|BYTES:([0-9a-f]+)\\|").find(output)!!.groupValues[1]
                    assertEquals("1b5f47693d33313b4f4b1b5c686921", bytes)
                } finally {
                    address?.let { runCatching { TerminalKillRpc.kill(session, it) } }
                    session.close()
                }
            }
        }
}

private class InputRecordingTransport(
    private val delegate: ByteStreamTransport,
) : ByteStreamTransport {
    private val bytes = ByteArrayOutputStream()

    @Volatile private var recording = false

    fun record() {
        recording = true
    }

    fun incoming(): ByteArray = synchronized(bytes) { bytes.toByteArray() }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val count = delegate.read(destination, offset, length)
        if (recording && count > 0) synchronized(bytes) { bytes.write(destination, offset, count) }
        return count
    }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int = delegate.write(source, offset, length)

    override fun close() = delegate.close()
}
