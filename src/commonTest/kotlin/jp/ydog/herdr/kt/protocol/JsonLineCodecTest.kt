package jp.ydog.herdr.kt.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class JsonLineCodecTest {
    @Test
    fun encodesOneUtf8MessagePerLineAndAcceptsTheExactByteLimit() {
        val codec = JsonLineCodec(JsonLineLimits(maxLineBytes = 4))

        assertContentEquals("1234\n".encodeToByteArray(), codec.encode("1234"))
    }

    @Test
    fun rejectsAByteLimitThatCanOverflowUtf8EncoderSizing() {
        val maxSafeBytes = Int.MAX_VALUE / 3

        assertFailsWith<IllegalArgumentException> {
            JsonLineLimits(maxLineBytes = maxSafeBytes + 1)
        }
        assertFailsWith<IllegalArgumentException> {
            JsonLineLimits(maxLineBytes = Int.MAX_VALUE)
        }
        JsonLineLimits(maxLineBytes = maxSafeBytes)
    }

    @Test
    fun preservesBinaryReadAheadAfterOnePlainMessage() {
        val codec = JsonLineCodec()
        val messageBytes = """{"id":1,"result":{"framed":true}}""".encodeToByteArray() + byteArrayOf('\n'.code.toByte())
        val framedBytes = byteArrayOf(0x00, 0xff.toByte(), 0x10, 0x0a)
        val input = messageBytes + framedBytes

        val result = codec.feed(input)

        assertEquals("""{"id":1,"result":{"framed":true}}""", result.message)
        assertEquals(messageBytes.size, result.bytesConsumed)
        assertContentEquals(framedBytes, input.copyOfRange(result.bytesConsumed, input.size))
    }

    @Test
    fun decodesSplitUtf8AndCombinedMessagesUsingConsumedByteCounts() {
        val codec = JsonLineCodec()
        val input = ("""{"text":"猫"}""" + "\n" + """{"id":2}""" + "\n").encodeToByteArray()
        val utf8PrefixSize = """{"text":""".encodeToByteArray().size + 1
        val split = utf8PrefixSize + 1
        assertEquals(0xe7.toByte(), input[split - 1])
        assertEquals(0x8c.toByte(), input[split])

        val partial = codec.feed(input, 0, split)
        assertEquals(null, partial.message)
        assertEquals(split, partial.bytesConsumed)

        var offset = split
        val firstLine = codec.feed(input, offset, input.size - offset)
        assertEquals("""{"text":"猫"}""", firstLine.message)
        offset += firstLine.bytesConsumed

        val secondLine = codec.feed(input, offset, input.size - offset)
        assertEquals("""{"id":2}""", secondLine.message)
        assertEquals(input.size, offset + secondLine.bytesConsumed)
    }

    @Test
    fun emitsFinalUnterminatedLineAtEofOnce() {
        val codec = JsonLineCodec()
        val input = """{"id":1}""".encodeToByteArray()
        assertEquals(null, codec.feed(input).message)

        assertEquals("""{"id":1}""", codec.endOfInput())
        assertEquals(null, codec.endOfInput())

        val terminated = JsonLineCodec()
        val completeLine = """{"id":2}""".encodeToByteArray() + byteArrayOf('\n'.code.toByte())
        assertEquals("""{"id":2}""", terminated.feed(completeLine).message)
        assertEquals(null, terminated.endOfInput())
    }

    @Test
    fun rejectsInvalidUtf8AtDelimiterAndAtEof() {
        val delimited = JsonLineCodec()
        assertFailsWith<JsonLineException> {
            delimited.feed(byteArrayOf(0xc3.toByte(), 0x28, '\n'.code.toByte()))
        }
        assertFailsWith<JsonLineException> { delimited.endOfInput() }
        assertFailsWith<JsonLineException> { delimited.feed("{}\n".encodeToByteArray()) }

        val unterminated = JsonLineCodec()
        assertEquals(null, unterminated.feed(byteArrayOf(0xc3.toByte())).message)
        assertFailsWith<JsonLineException> { unterminated.endOfInput() }
    }

    @Test
    fun enforcesConfiguredUtf8ByteLimitsAndDoesNotEmitRejectedPrefixes() {
        val exactBoundary = JsonLineCodec(JsonLineLimits(maxLineBytes = 3))
        assertEquals("猫", exactBoundary.feed("猫\n".encodeToByteArray()).message)

        val tooLargeUtf8 = JsonLineCodec(JsonLineLimits(maxLineBytes = 2))
        assertFailsWith<JsonLineException> { tooLargeUtf8.encode("猫") }

        val rejectedLine = JsonLineCodec(JsonLineLimits(maxLineBytes = 2))
        assertFailsWith<JsonLineException> { rejectedLine.feed("{}x".encodeToByteArray()) }
        assertFailsWith<JsonLineException> { rejectedLine.endOfInput() }
        assertFailsWith<JsonLineException> { rejectedLine.feed("{}\n".encodeToByteArray()) }
    }

    @Test
    fun rejectsLineFeedsAndMalformedUtf16ButAllowsCrWhitespace() {
        val codec = JsonLineCodec()

        assertFailsWith<JsonLineException> { codec.encode("{}\n{}") }
        assertFailsWith<JsonLineException> { codec.encode("\uD800") }
        assertContentEquals("{}\r\n".encodeToByteArray(), codec.encode("{}\r"))
        assertEquals("{}\r", JsonLineCodec().feed("{}\r\n".encodeToByteArray()).message)
    }
}
