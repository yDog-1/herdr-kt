package jp.ydog.herdr.kt.protocol

private const val DEFAULT_MAX_LINE_BYTES = 1_048_576
private const val MAX_LINE_BYTES = Int.MAX_VALUE / 3
private const val INITIAL_BUFFER_SIZE = 128

/** A caller-configurable resource limit. Core does not specify a JSONL line limit.
 *
 * [maxLineBytes] must be between 1 and `Int.MAX_VALUE / 3`. This cap keeps UTF-8
 * encoder size calculations and the appended LF length within `Int`. It does not
 * guarantee that the runtime can allocate a line of that size.
 */
public data class JsonLineLimits(
    /** Maximum UTF-8 bytes in one line, excluding LF. Defaults to 1 MiB. */
    public val maxLineBytes: Int = DEFAULT_MAX_LINE_BYTES,
) {
    init {
        require(maxLineBytes in 1..MAX_LINE_BYTES) {
            "maxLineBytes must be between 1 and $MAX_LINE_BYTES"
        }
    }
}

/** Failure while encoding or decoding one JSONL message.
 *
 * Invalid UTF-8 or an over-limit line leaves the decoder unusable. Discard it and create a new codec.
 */
public class JsonLineException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

/** One result from [JsonLineCodec.feed]. */
public data class JsonLineRead(
    /** The complete decoded line, or `null` if this read ended before LF. */
    public val message: String?,
    /** Bytes consumed from the supplied range.
     *
     * Feed any suffix back to [JsonLineCodec.feed] in plain mode. After a negotiated switch, pass it
     * unchanged to the framed decoder.
     */
    public val bytesConsumed: Int,
)

/** Encodes messages and incrementally decodes newline-delimited UTF-8 JSON text.
 *
 * The codec handles line framing and UTF-8 only; callers parse each returned line as JSON.
 * [feed] stops after the first LF. Feed any suffix back to it in plain mode; after a negotiated switch,
 * pass the suffix unchanged to the framed decoder.
 * A final non-empty line is returned by [endOfInput] even without a trailing newline.
 */
public class JsonLineCodec(
    private val limits: JsonLineLimits = JsonLineLimits(),
) {
    private var pending = ByteArray(0)
    private var pendingSize = 0
    private var ended = false
    private var failed = false

    /** Encodes one message, rejecting LF and malformed UTF-16. The byte limit excludes the appended LF. */
    public fun encode(message: String): ByteArray {
        val byteLength = utf8LengthWithinLimit(message)
        val bytes = message.encodeToByteArray()
        check(bytes.size == byteLength)
        return ByteArray(bytes.size + 1).also { encoded ->
            bytes.copyInto(encoded)
            encoded[bytes.size] = NEWLINE
        }
    }

    /** Adds bytes from a transport read and stops after the first complete line. */
    public fun feed(
        bytes: ByteArray,
        offset: Int = 0,
        length: Int = bytes.size - offset,
    ): JsonLineRead {
        checkCanDecode()
        if (offset < 0 || length < 0 || offset > bytes.size - length) {
            throw IndexOutOfBoundsException("Invalid byte range")
        }
        for (index in offset until offset + length) {
            val byte = bytes[index]
            if (byte == NEWLINE) {
                val message = decodePending()
                pendingSize = 0
                return JsonLineRead(message, index - offset + 1)
            }
            append(byte)
        }
        return JsonLineRead(null, length)
    }

    /** Marks the byte stream complete and returns a final unterminated message, if present. */
    public fun endOfInput(): String? {
        if (failed) throw JsonLineException("Cannot finish a JSONL decoder after invalid input")
        if (ended) return null
        ended = true
        return if (pendingSize == 0) {
            null
        } else {
            decodePending().also { pendingSize = 0 }
        }
    }

    private fun append(byte: Byte) {
        if (pendingSize == limits.maxLineBytes) {
            failed = true
            throw lineTooLong(pendingSize.toLong() + 1)
        }
        if (pendingSize == pending.size) {
            val newSize =
                minOf(
                    maxOf(INITIAL_BUFFER_SIZE.toLong(), pending.size.toLong() * 2),
                    limits.maxLineBytes.toLong(),
                ).toInt()
            pending = pending.copyOf(newSize)
        }
        pending[pendingSize++] = byte
    }

    private fun decodePending(): String =
        try {
            pending.decodeToString(endIndex = pendingSize, throwOnInvalidSequence = true)
        } catch (error: CharacterCodingException) {
            failed = true
            throw JsonLineException("JSONL message is not valid UTF-8", error)
        }

    private fun utf8LengthWithinLimit(message: String): Int {
        var bytes = 0L
        var index = 0
        while (index < message.length) {
            val current = message[index].code
            ensureNotLineFeed(current)
            val charBytes =
                when {
                    current <= 0x7f -> {
                        1
                    }

                    current <= 0x7ff -> {
                        2
                    }

                    current in HIGH_SURROGATE_RANGE &&
                        index + 1 < message.length && message[index + 1].code in LOW_SURROGATE_RANGE -> {
                        index += 1
                        4
                    }

                    current in HIGH_SURROGATE_RANGE || current in LOW_SURROGATE_RANGE -> {
                        throw JsonLineException("JSONL message contains malformed UTF-16")
                    }

                    else -> {
                        3
                    }
                }
            bytes += charBytes
            ensureWithinLimit(bytes)
            index += 1
        }
        return bytes.toInt()
    }

    private fun ensureNotLineFeed(char: Int) {
        if (char == '\n'.code) {
            throw JsonLineException("JSONL message must not contain LF")
        }
    }

    private fun ensureWithinLimit(size: Long) {
        if (size > limits.maxLineBytes) throw lineTooLong(size)
    }

    private fun checkCanDecode() {
        if (failed) throw JsonLineException("Cannot continue a JSONL decoder after invalid input")
        if (ended) throw JsonLineException("Cannot feed bytes after endOfInput")
    }

    private fun lineTooLong(size: Long) =
        JsonLineException(
            "JSONL message exceeds the configured maximum of ${limits.maxLineBytes} bytes (at least $size)",
        )

    private companion object {
        const val NEWLINE: Byte = 0x0a
        val HIGH_SURROGATE_RANGE = 0xd800..0xdbff
        val LOW_SURROGATE_RANGE = 0xdc00..0xdfff
    }
}
