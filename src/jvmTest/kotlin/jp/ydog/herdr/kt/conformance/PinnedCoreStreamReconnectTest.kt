package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.LabelsEvent
import jp.ydog.herdr.kt.events.SubscriptionEnd
import jp.ydog.herdr.kt.events.SubscriptionEndedException
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.PinnedCoreAttach
import jp.ydog.herdr.kt.session.SessionException
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val WINDOW = 256 * 1024
private const val DEADLINE = 15_000L

class PinnedCoreStreamReconnectTest {
    @Test
    fun reconnectsToFreshSnapshotAndPaintOfLiveTerminal(): Unit =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val control = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                try {
                    val address = PinnedCoreAttach.run(control, program)
                    try {
                        awaitTerminalText(control, address, "before")
                        disconnectStalledViewer(core, control, address)

                        TerminalLabelRpc.label(control, mapOf("reconnect" to "offline"), address)
                        TerminalSendRpc.send(control, address, "offline")
                        awaitTerminalText(control, address, "got-offline")

                        verifyFreshViewer(core, control, address)
                    } finally {
                        TerminalKillRpc.kill(control, address)
                    }
                } finally {
                    control.close()
                }
            }
        }

    private suspend fun disconnectStalledViewer(
        core: PinnedCoreFixture,
        control: HerdrSession,
        address: String,
    ) {
        val wire = ReconnectWire(LocalProcessTransport.start(core.transportConfig()))
        val first = HerdrSession.connect(wire, framed = true)
        try {
            wire.framed = true
            val subscription = Events.subscribe(first)
            val original = subscription.snapshot.terminals.single { it.address == address }
            assertTrue(original.labels.isEmpty())
            val stream = attach(first, address)
            val paint = awaitOutput(stream, "before")
            TerminalSendRpc.send(control, address, "flood-old")
            awaitTerminalText(control, address, "end-flood-old")
            wire.awaitData(stream.channel, paint.size + WINDOW)
            wire.assertCredits(stream.channel, paint.size)

            wire.close()
            withTimeout(DEADLINE) {
                while (!first.isClosed) delay(10)
                val ended = assertFailsWith<SubscriptionEndedException> { subscription.receive() }
                assertIs<SubscriptionEnd.SessionEnded>(ended.end)
                assertFailsWith<SessionException> { stream.receive() }
                assertFailsWith<SessionException> { stream.write("stale\r".encodeToByteArray()) }
            }
        } finally {
            first.close()
        }
    }

    private suspend fun verifyFreshViewer(
        core: PinnedCoreFixture,
        control: HerdrSession,
        address: String,
    ) {
        val wire = ReconnectWire(LocalProcessTransport.start(core.transportConfig()))
        val second = HerdrSession.connect(wire, framed = true)
        try {
            wire.framed = true
            val subscription = Events.subscribe(second)
            val snapshot = subscription.snapshot
            assertEquals(mapOf("reconnect" to "offline"), snapshot.terminals.single { it.address == address }.labels)
            val stream = attach(second, address)
            TerminalSendRpc.send(control, address, "flood-new")
            awaitTerminalText(control, address, "end-flood-new")
            wire.awaitData(stream.channel, WINDOW)
            assertTrue(wire.credits().isEmpty(), "no client CREDIT before the first receive")
            val output = awaitOutput(stream, "end-flood-new")
            val text = output.decodeToString()
            assertTrue(text.startsWith("\u0018"), "the first DATA is a repaint")
            assertTrue(text.indexOf("got-offline") in 0 until text.indexOf("end-flood-new"))
            assertTrue(output.size > WINDOW, "consuming DATA allowed Core to send past the starting window")
            wire.assertCredits(stream.channel, output.size)

            stream.write("online\r".encodeToByteArray())
            awaitOutput(stream, "got-online")
            TerminalLabelRpc.label(control, mapOf("reconnect" to "online"), address)
            withTimeout(DEADLINE) {
                while (true) {
                    val event = subscription.receive()
                    if (event is LabelsEvent && event.terminal == address) {
                        assertEquals(mapOf("reconnect" to "online"), event.labels)
                        assertTrue(event.seq > snapshot.seq)
                        break
                    }
                }
            }
        } finally {
            second.close()
        }
    }

    private suspend fun attach(
        session: HerdrSession,
        address: String,
    ): ChannelStream {
        val features = session.hello.getValue("features").jsonArray
        assertTrue(features.any { it.jsonPrimitive.content == "automatic_input" })
        val attached = TerminalAttachRpc.attach(session, 80u, 24u, address)
        assertEquals(address, attached.terminal.address)
        assertTrue(attached.automaticInput)
        return assertNotNull(session.stream(attached.channel))
    }

    private suspend fun awaitTerminalText(
        session: HerdrSession,
        address: String,
        marker: String,
    ) {
        withTimeout(DEADLINE) {
            while (!TerminalReadRpc.read(session, address).text.contains(marker)) delay(25)
        }
    }

    private suspend fun awaitOutput(
        stream: ChannelStream,
        marker: String,
    ): ByteArray =
        withTimeout(DEADLINE) {
            val output = ByteArrayOutputStream()
            while (!output.toString(Charsets.UTF_8).contains(marker)) {
                val event = assertIs<ChannelEvent.Data>(stream.receive())
                output.write(event.bytes)
            }
            output.toByteArray()
        }

    private val program =
        """
        stty -echo -opost || exit 1
        printf 'before\r\n'
        while IFS= read -r line; do
            case "${'$'}line" in
                flood-*) head -c $WINDOW /dev/zero | tr '\000' x; printf '\r\nend-%s\r\n' "${'$'}line";;
                *) printf '\033[2J\033[Hgot-%s\r\n' "${'$'}line";;
            esac
        done
        """.trimIndent()
}

private class ReconnectWire(
    private val delegate: ByteStreamTransport,
) : ByteStreamTransport by delegate {
    private val inbound = ByteArrayOutputStream()
    private val outbound = ByteArrayOutputStream()

    @Volatile
    var framed = false

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int =
        delegate.read(destination, offset, length).also { count ->
            if (framed && count > 0) inbound.write(destination, offset, count)
        }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int =
        delegate.write(source, offset, length).also { count ->
            if (framed && count > 0) outbound.write(source, offset, count)
        }

    suspend fun awaitData(
        channel: UInt,
        expected: Int,
    ) {
        withTimeout(DEADLINE) {
            while (true) {
                val actual = frames(inbound).filter { it.channel == channel && it.kind == 0 }.sumOf { it.payload.size }
                if (actual >= expected) {
                    assertEquals(expected, actual, "DATA at the credit boundary")
                    break
                }
                delay(10)
            }
        }
    }

    fun credits(): List<Pair<UInt, Int>> =
        frames(outbound).filter { it.kind == 1 }.map {
            assertEquals(4, it.payload.size)
            it.channel to ByteBuffer.wrap(it.payload).order(ByteOrder.LITTLE_ENDIAN).int
        }

    fun assertCredits(
        channel: UInt,
        consumed: Int,
    ) {
        val credits = credits()
        assertEquals(setOf(channel), credits.map { it.first }.toSet())
        assertEquals(consumed, credits.sumOf { it.second }, "wire CREDIT must match consumed DATA")
    }

    private fun frames(bytes: ByteArrayOutputStream): List<RecordedFrame> =
        buildList {
            val buffer = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
            while (buffer.remaining() >= 9) {
                val channel = buffer.int.toUInt()
                val kind = buffer.get().toInt() and 0xff
                val length = buffer.int
                if (length > buffer.remaining()) break
                add(RecordedFrame(channel, kind, ByteArray(length).also { buffer.get(it) }))
            }
        }
}

private data class RecordedFrame(
    val channel: UInt,
    val kind: Int,
    val payload: ByteArray,
)
