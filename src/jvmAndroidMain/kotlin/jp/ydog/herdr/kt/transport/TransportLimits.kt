package jp.ydog.herdr.kt.transport

/** Local resource policy shared by every byte-stream transport. */
internal object TransportLimits {
    const val DEFAULT_STDERR_TAIL_BYTES: Int = 4096
    const val MAX_STDERR_TAIL_BYTES: Int = 64 * 1024
    const val DEFAULT_TERMINATION_GRACE_MILLIS: Long = 500
    const val MAX_TERMINATION_GRACE_MILLIS: Long = 10_000
    const val DEFAULT_MAX_PENDING_READS: Int = 16
    const val DEFAULT_MAX_PENDING_WRITES: Int = 16
    const val MAX_PENDING_OPERATIONS: Int = 64
    const val DEFAULT_MAX_READ_BYTES: Int = 1024 * 1024
    const val DEFAULT_MAX_WRITE_BYTES: Int = 1024 * 1024
    const val MAX_IO_BYTES: Int = 16 * 1024 * 1024
}
