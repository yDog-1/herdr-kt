package jp.ydog.herdr.kt.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BinaryFrameCodecTest {
    @Test
    fun encodesAndDecodesAnIndependentLittleEndianVector() {
        val expected =
            byteArrayOf(
                0x78,
                0x56,
                0x34,
                0x12,
                0x06,
                0x03,
                0x00,
                0x00,
                0x00,
                0x00,
                0x7f,
                0xff.toByte(),
            )
        val frame = BinaryFrame(0x12345678u, 6u, byteArrayOf(0x00, 0x7f, 0xff.toByte()))

        assertContentEquals(expected, BinaryFrameCodec().encode(frame))
        assertFrameEquals(frame, BinaryFrameCodec().feed(expected).single())
    }

    @Test
    fun decodesPartialHeaderAndPayloadThenConsecutiveFrames() {
        val first = byteArrayOf(0x01, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x41, 0x42)
        val second =
            byteArrayOf(
                0xff.toByte(),
                0xff.toByte(),
                0xff.toByte(),
                0xff.toByte(),
                0x7f,
                0x00,
                0x00,
                0x00,
                0x00,
            )
        val decoder = BinaryFrameCodec()

        assertEquals(emptyList(), decoder.feed(first, 0, 4))
        assertEquals(emptyList(), decoder.feed(first, 4, 6))
        val completed = decoder.feed(first + second, 10, 10)
        assertEquals(2, completed.size)
        assertFrameEquals(BinaryFrame(1u, 0u, byteArrayOf(0x41, 0x42)), completed[0])
        assertFrameEquals(BinaryFrame(UInt.MAX_VALUE, 127u, byteArrayOf()), completed[1])
    }

    @Test
    fun decodesFramesInReadAheadAfterThePlainReply() {
        val reply = """{"jsonrpc":"2.0","id":1,"result":{"framed":true}}""".encodeToByteArray() + byteArrayOf(0x0a)
        val frame = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x7b, 0x7d)
        val combined = reply + frame
        val plainRead = JsonLineCodec().feed(combined)

        assertEquals("""{"jsonrpc":"2.0","id":1,"result":{"framed":true}}""", plainRead.message)
        assertFrameEquals(
            BinaryFrame(0u, 0u, "{}".encodeToByteArray()),
            BinaryFrameCodec().feed(combined, plainRead.bytesConsumed).single(),
        )
    }

    @Test
    fun rejectsOversizedLengthBeforeReadingPayloadAndAcceptsTheConfiguredBoundary() {
        val oversizedHeader = byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 1)
        assertFailsWith<BinaryFrameException> { BinaryFrameCodec().feed(oversizedHeader) }

        val limited = BinaryFrameCodec(BinaryFrameLimits(maxPayloadBytes = 2))
        assertContentEquals(
            byteArrayOf(0, 0, 0, 0, 0, 2, 0, 0, 0, 0x41, 0x42),
            limited.encode(BinaryFrame(0u, 0u, byteArrayOf(0x41, 0x42))),
        )
        assertFailsWith<BinaryFrameException> {
            limited.encode(BinaryFrame(0u, 0u, byteArrayOf(0x41, 0x42, 0x43)))
        }

        val coreLimit = BinaryFrameLimits.CORE_MAX_PAYLOAD_BYTES
        val maximumPayload = ByteArray(coreLimit)
        val maximumEncoded = BinaryFrameCodec().encode(BinaryFrame(0u, 0u, maximumPayload))
        assertEquals(coreLimit + 9, maximumEncoded.size)
        assertContentEquals(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1), maximumEncoded.copyOfRange(0, 9))
        val maximumDecoded = BinaryFrameCodec().feed(maximumEncoded).single()
        assertEquals(coreLimit, maximumDecoded.payload.size)
        assertEquals(0, maximumDecoded.payload.first())
        assertEquals(0, maximumDecoded.payload.last())
    }

    @Test
    fun rejectsTruncatedHeadersAndPayloadsAtEndOfInput() {
        val partialHeader = BinaryFrameCodec()
        assertEquals(emptyList(), partialHeader.feed(byteArrayOf(0x01, 0x02)))
        assertFailsWith<BinaryFrameException> { partialHeader.endOfInput() }

        val partialPayload = BinaryFrameCodec()
        val headerAndPartialPayload = byteArrayOf(0, 0, 0, 0, 0, 2, 0, 0, 0, 0x41)
        assertEquals(emptyList(), partialPayload.feed(headerAndPartialPayload))
        assertFailsWith<BinaryFrameException> { partialPayload.endOfInput() }
    }

    @Test
    fun acceptsUnknownKindAsOpaquePayloadAndRejectsLimitsAboveCoreMaximum() {
        val unknownKind = byteArrayOf(0, 0, 0, 0, 0x7f, 1, 0, 0, 0, 0x55)
        assertFrameEquals(BinaryFrame(0u, 127u, byteArrayOf(0x55)), BinaryFrameCodec().feed(unknownKind).single())
        assertFailsWith<IllegalArgumentException> {
            BinaryFrameLimits(maxPayloadBytes = BinaryFrameLimits.CORE_MAX_PAYLOAD_BYTES + 1)
        }
    }

    private fun assertFrameEquals(
        expected: BinaryFrame,
        actual: BinaryFrame,
    ) {
        assertEquals(expected.channel, actual.channel)
        assertEquals(expected.kind, actual.kind)
        assertContentEquals(expected.payload, actual.payload)
    }
}
