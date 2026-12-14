package jp.ydog.herdr.kt.transport

/** A connected, bidirectional byte stream that preserves byte order and does not add message boundaries.
 *
 * Reads may return fewer bytes than requested. A read returns `-1` only at EOF and returns `0` only when
 * the requested length is zero. Writes may accept fewer bytes than requested; retry the remaining range. A zero-length
 * operation returns `0`. Each call rejects an invalid array range with [IndexOutOfBoundsException].
 *
 * The caller owns each array and may reuse it after the operation returns. An implementation must not retain
 * an array after returning. Cancellation requests connection shutdown; the call may wait for implementation-specific
 * cleanup. Call [close] when the caller must observe shutdown completion or failure. */
public interface ByteStreamTransport {
    /** Reads up to [length] bytes, returning a short count when fewer bytes are currently available. */
    public suspend fun read(
        destination: ByteArray,
        offset: Int = 0,
        length: Int = destination.size - offset,
    ): Int

    /** Writes up to [length] bytes and returns the number accepted. The caller retries any remaining bytes. */
    public suspend fun write(
        source: ByteArray,
        offset: Int = 0,
        length: Int = source.size - offset,
    ): Int

    /** Closes both directions. Repeated calls must be safe; implementations may retry incomplete shutdown. */
    public fun close()
}

/** Writes the full requested range, retrying short writes until every byte is accepted. */
public suspend fun ByteStreamTransport.writeFully(
    source: ByteArray,
    offset: Int = 0,
    length: Int = source.size - offset,
) {
    if (offset < 0 || length < 0 || offset > source.size - length) {
        throw IndexOutOfBoundsException("Invalid byte range")
    }

    var written = 0
    while (written < length) {
        val remaining = length - written
        val accepted = write(source, offset + written, remaining)
        check(accepted in 1..remaining) { "write returned an invalid byte count" }
        written += accepted
    }
}
