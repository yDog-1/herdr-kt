package jp.ydog.herdr.kt.protocol

private const val UINT_BYTES = 4
private const val KIND_BYTES = 1
private const val BITS_PER_BYTE = 8
private const val FRAME_CHANNEL_OFFSET = 0
private const val FRAME_KIND_OFFSET = UINT_BYTES
private const val FRAME_LENGTH_OFFSET = UINT_BYTES + KIND_BYTES
private const val FRAME_HEADER_BYTES = UINT_BYTES * 2 + KIND_BYTES

/** One wire frame. Payload bytes stay opaque to the binary framing codec. */
public class BinaryFrame(
    /** Logical channel identifier from the frame header. Channel zero carries RPC messages. */
    public val channel: UInt,
    /** Wire operation byte. The codec does not interpret or validate operation kinds. */
    public val kind: UByte,
    /** Frame body. This array is not copied by the constructor. */
    public val payload: ByteArray,
)

/** A caller-configurable payload limit that cannot exceed Core's wire maximum. */
public data class BinaryFrameLimits(
    /** Maximum accepted body size in bytes, including zero and excluding the frame header. */
    public val maxPayloadBytes: Int = BinaryFrameLimits.CORE_MAX_PAYLOAD_BYTES,
) {
    init {
        require(maxPayloadBytes in 0..CORE_MAX_PAYLOAD_BYTES) {
            "maxPayloadBytes must be between 0 and $CORE_MAX_PAYLOAD_BYTES"
        }
    }

    /** The payload ceiling defined by the pinned wire specification. */
    public companion object {
        /** Maximum payload size in the pinned Core wire protocol. */
        public const val CORE_MAX_PAYLOAD_BYTES: Int = 16 * 1024 * 1024
    }
}

/** Binary framing, payload-limit, or decoder-state error. */
public class BinaryFrameException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

/** Encodes frames and incrementally decodes the pinned Core binary wire format. */
public class BinaryFrameCodec(
    private val limits: BinaryFrameLimits = BinaryFrameLimits(),
) {
    private val header = ByteArray(FRAME_HEADER_BYTES)
    private var headerSize = 0
    private var channel = 0u
    private var kind = 0u.toUByte()
    private var payload = ByteArray(0)
    private var payloadSize = 0
    private var readingPayload = false
    private var ended = false
    private var failed = false

    /** Encodes one frame after checking the configured payload limit. */
    public fun encode(frame: BinaryFrame): ByteArray {
        checkPayloadLimit(frame.payload.size)
        return ByteArray(FRAME_HEADER_BYTES + frame.payload.size).also { output ->
            writeUIntLittleEndian(frame.channel, output, FRAME_CHANNEL_OFFSET)
            output[FRAME_KIND_OFFSET] = frame.kind.toByte()
            writeUIntLittleEndian(frame.payload.size.toUInt(), output, FRAME_LENGTH_OFFSET)
            frame.payload.copyInto(output, FRAME_HEADER_BYTES)
        }
    }

    /** Adds bytes and returns each complete frame, retaining at most one incomplete frame. */
    public fun feed(
        bytes: ByteArray,
        offset: Int = 0,
        length: Int = bytes.size - offset,
    ): List<BinaryFrame> {
        checkCanDecode()
        if (offset < 0 || length < 0 || offset > bytes.size - length) {
            throw IndexOutOfBoundsException("Invalid byte range")
        }

        val frames = mutableListOf<BinaryFrame>()
        var cursor = offset
        val end = offset + length
        while (cursor < end) {
            if (!readingPayload) {
                val copied = minOf(FRAME_HEADER_BYTES - headerSize, end - cursor)
                bytes.copyInto(header, headerSize, cursor, cursor + copied)
                headerSize += copied
                cursor += copied
                if (headerSize < FRAME_HEADER_BYTES) continue
                try {
                    readHeader()
                } catch (error: BinaryFrameException) {
                    failed = true
                    throw error
                }
                if (payload.isEmpty()) {
                    frames += BinaryFrame(channel, kind, payload)
                    resetFrame()
                } else {
                    readingPayload = true
                }
            } else {
                val copied = minOf(payload.size - payloadSize, end - cursor)
                bytes.copyInto(payload, payloadSize, cursor, cursor + copied)
                payloadSize += copied
                cursor += copied
                if (payloadSize == payload.size) {
                    frames += BinaryFrame(channel, kind, payload)
                    resetFrame()
                }
            }
        }
        return frames
    }

    /** Marks the stream complete, rejecting a partial header or payload. */
    public fun endOfInput() {
        if (failed) throw BinaryFrameException("Cannot finish a binary frame decoder after invalid input")
        if (ended) return
        ended = true
        if (headerSize != 0 || readingPayload) {
            failed = true
            throw BinaryFrameException("End of input inside a binary frame")
        }
    }

    private fun readHeader() {
        channel = readUIntLittleEndian(header, FRAME_CHANNEL_OFFSET)
        kind = header[FRAME_KIND_OFFSET].toUByte()
        val payloadLength = readUIntLittleEndian(header, FRAME_LENGTH_OFFSET)
        if (payloadLength > limits.maxPayloadBytes.toUInt()) {
            throw BinaryFrameException(
                "Frame payload of $payloadLength bytes exceeds the configured maximum " +
                    "of ${limits.maxPayloadBytes} bytes",
            )
        }
        payload = ByteArray(payloadLength.toInt())
        payloadSize = 0
        readingPayload = payload.isNotEmpty()
    }

    private fun resetFrame() {
        headerSize = 0
        payload = ByteArray(0)
        payloadSize = 0
        readingPayload = false
    }

    private fun checkPayloadLimit(size: Int) {
        if (size > limits.maxPayloadBytes) {
            throw BinaryFrameException(
                "Frame payload of $size bytes exceeds the configured maximum " +
                    "of ${limits.maxPayloadBytes} bytes",
            )
        }
    }

    private fun checkCanDecode() {
        if (failed) throw BinaryFrameException("Cannot continue a binary frame decoder after invalid input")
        if (ended) throw BinaryFrameException("Cannot feed bytes after endOfInput")
    }

    private fun readUIntLittleEndian(
        bytes: ByteArray,
        offset: Int,
    ): UInt {
        var value = 0u
        for (index in 0 until UINT_BYTES) {
            value = value or (bytes[offset + index].toUByte().toUInt() shl (index * BITS_PER_BYTE))
        }
        return value
    }

    private fun writeUIntLittleEndian(
        value: UInt,
        bytes: ByteArray,
        offset: Int,
    ) {
        for (index in 0 until UINT_BYTES) {
            bytes[offset + index] = (value shr (index * BITS_PER_BYTE)).toByte()
        }
    }
}
