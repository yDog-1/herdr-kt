package dev.herdr.sdk.transport

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Configuration for a child process exposing the Herdr byte-stream protocol.
 *
 * Read and write calls accept at most the configured bytes per operation; active-plus-queued counts are also bounded.
 */
public class LocalProcessConfig(
    public val executable: String,
    arguments: List<String> = emptyList(),
    environment: Map<String, String> = emptyMap(),
    public val workingDirectory: Path? = null,
    public val stderrTailBytes: Int = DEFAULT_STDERR_TAIL_BYTES,
    public val terminationGraceMillis: Long = DEFAULT_TERMINATION_GRACE_MILLIS,
    public val maxPendingReads: Int = DEFAULT_MAX_PENDING_READS,
    public val maxPendingWrites: Int = DEFAULT_MAX_PENDING_WRITES,
    public val maxReadBytes: Int = DEFAULT_MAX_READ_BYTES,
    public val maxWriteBytes: Int = DEFAULT_MAX_WRITE_BYTES,
) {
    public val arguments: List<String> = Collections.unmodifiableList(ArrayList(arguments))
    public val environment: Map<String, String> = Collections.unmodifiableMap(LinkedHashMap(environment))

    init {
        require(executable.isNotBlank()) { "executable must not be blank" }
        require(this.arguments.none { '\u0000' in it }) { "arguments must not contain NUL" }
        require(this.environment.keys.all { it.isNotEmpty() && '=' !in it && '\u0000' !in it }) {
            "environment contains an invalid variable name"
        }
        require(this.environment.values.none { '\u0000' in it }) { "environment values must not contain NUL" }
        require(stderrTailBytes in 0..MAX_STDERR_TAIL_BYTES) {
            "stderrTailBytes must be between 0 and $MAX_STDERR_TAIL_BYTES"
        }
        require(terminationGraceMillis in 0..MAX_TERMINATION_GRACE_MILLIS) {
            "terminationGraceMillis must be between 0 and $MAX_TERMINATION_GRACE_MILLIS"
        }
        require(maxPendingReads in 1..MAX_PENDING_OPERATIONS) {
            "maxPendingReads must be between 1 and $MAX_PENDING_OPERATIONS"
        }
        require(maxPendingWrites in 1..MAX_PENDING_OPERATIONS) {
            "maxPendingWrites must be between 1 and $MAX_PENDING_OPERATIONS"
        }
        require(maxReadBytes in 1..MAX_IO_BYTES) { "maxReadBytes must be between 1 and $MAX_IO_BYTES" }
        require(maxWriteBytes in 1..MAX_IO_BYTES) { "maxWriteBytes must be between 1 and $MAX_IO_BYTES" }
    }

    public companion object {
        public const val DEFAULT_STDERR_TAIL_BYTES: Int = 4096
        public const val MAX_STDERR_TAIL_BYTES: Int = 64 * 1024
        public const val DEFAULT_TERMINATION_GRACE_MILLIS: Long = 500
        public const val MAX_TERMINATION_GRACE_MILLIS: Long = 10_000
        public const val DEFAULT_MAX_PENDING_READS: Int = 16
        public const val DEFAULT_MAX_PENDING_WRITES: Int = 16
        public const val MAX_PENDING_OPERATIONS: Int = 64
        public const val DEFAULT_MAX_READ_BYTES: Int = 1024 * 1024
        public const val DEFAULT_MAX_WRITE_BYTES: Int = 1024 * 1024
        public const val MAX_IO_BYTES: Int = 16 * 1024 * 1024
    }
}

/** A child-process operation failed. Messages do not include the command, environment, or stream contents. */
public class ProcessTransportException(
    message: String,
) : IOException(message)

/** A JVM transport owning one process and its stdin, stdout, and bounded stderr diagnostics. */
public class LocalProcessTransport private constructor(
    private val process: Process,
    private val stderrTail: DiagnosticTail,
    private val terminationGraceMillis: Long,
    maxPendingReads: Int,
    maxPendingWrites: Int,
    private val maxReadBytes: Int,
    private val maxWriteBytes: Int,
) : ByteStreamTransport {
    private val input = process.inputStream
    private val output = process.outputStream
    private val lifecycleLock = Any()
    private val readCopyLock = Any()
    private val readExecutor = operationExecutor("read")
    private val writeExecutor = operationExecutor("write")
    private val readGate = OperationGate(maxPendingReads)
    private val writeGate = OperationGate(maxPendingWrites)

    @Volatile private var closed = false

    init {
        Thread({
            val buffer = ByteArray(1024)
            try {
                process.errorStream.use { stream ->
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        stderrTail.append(buffer, count)
                    }
                }
            } catch (_: IOException) {
            }
        }, "herdr-process-stderr").apply { isDaemon = true }.start()
    }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        checkRange(destination.size, offset, length)
        if (length == 0) return 0
        if (!readGate.tryAcquire()) throw ProcessTransportException("Too many pending read operations")
        try {
            checkOpen()
            val result =
                performIo(readExecutor, readCopyLock) {
                    val bytes = ByteArray(minOf(length, maxReadBytes))
                    val count = input.read(bytes)
                    count to bytes
                }
            val (count, bytes) = result
            if (count > 0) {
                val context = currentCoroutineContext()
                synchronized(readCopyLock) {
                    context.ensureActive()
                    bytes.copyInto(destination, offset, 0, count)
                }
            }
            return count
        } finally {
            readGate.release()
        }
    }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        checkRange(source.size, offset, length)
        if (length == 0) return 0
        if (!writeGate.tryAcquire()) throw ProcessTransportException("Too many pending write operations")
        try {
            checkOpen()
            val accepted = minOf(length, maxWriteBytes)
            val copy = source.copyOfRange(offset, offset + accepted)
            return performIo(writeExecutor) {
                output.write(copy)
                output.flush()
                accepted
            }
        } finally {
            writeGate.release()
        }
    }

    /** Waits for and returns the child process exit status. */
    public suspend fun awaitExit(): Int =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { terminateAfterCancellation() }
            process.onExit().whenComplete { exited, failure ->
                if (failure == null) {
                    continuation.resume(exited.exitValue())
                } else {
                    continuation.resumeWith(Result.failure(ProcessTransportException("Child process wait failed")))
                }
            }
        }

    /** Returns a copy of the bounded stderr tail; stdout is never included. */
    public fun stderrTail(): ByteArray = stderrTail.snapshot()

    override fun close() {
        synchronized(lifecycleLock) {
            closed = true
            var interrupted = Thread.interrupted()
            try {
                val processHandle = process.toHandle()
                if (processHandle.isAlive) {
                    processHandle.destroy()
                    if (!waitForExit(terminationGraceMillis) { interrupted = true }) {
                        processHandle.destroyForcibly()
                        if (!waitForExit(FORCE_WAIT_MILLIS) { interrupted = true }) {
                            throw ProcessTransportException("Child process did not exit after forced termination")
                        }
                    }
                }
            } finally {
                if (!process.isAlive) {
                    runCatching { output.close() }
                    runCatching { input.close() }
                    runCatching { process.errorStream.close() }
                }
                readExecutor.shutdown()
                writeExecutor.shutdown()
                if (interrupted || Thread.currentThread().isInterrupted) Thread.currentThread().interrupt()
            }
        }
    }

    private fun waitForExit(
        timeoutMillis: Long,
        onInterrupted: () -> Unit,
    ): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        var exited = !process.isAlive
        while (!exited && process.isAlive) {
            val remainingNanos = deadline - System.nanoTime()
            if (remainingNanos <= 0) break
            try {
                exited = process.waitFor(remainingNanos, TimeUnit.NANOSECONDS)
            } catch (_: InterruptedException) {
                onInterrupted()
            }
        }
        return exited || !process.isAlive
    }

    private fun checkOpen() {
        if (closed) throw ProcessTransportException("Transport is closed")
    }

    private suspend fun <T> performIo(
        executor: Executor,
        cancellationBarrier: Any? = null,
        operation: () -> T,
    ): T =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation {
                if (cancellationBarrier != null) synchronized(cancellationBarrier) {}
                terminateAfterCancellation()
            }
            try {
                executor.execute {
                    try {
                        continuation.resume(operation())
                    } catch (_: IOException) {
                        continuation.resumeWith(Result.failure(ProcessTransportException("Child process I/O failed")))
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        continuation.resumeWith(
                            Result.failure(ProcessTransportException("Child process operation interrupted")),
                        )
                    } catch (_: Exception) {
                        continuation.resumeWith(
                            Result.failure(ProcessTransportException("Child process operation failed")),
                        )
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                continuation.resumeWith(Result.failure(ProcessTransportException("Child process I/O unavailable")))
            }
        }

    private fun terminateAfterCancellation() {
        runCatching { close() }
    }

    public companion object {
        private const val FORCE_WAIT_MILLIS = 5_000L

        private fun operationExecutor(direction: String): ExecutorService =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "herdr-process-$direction").apply { isDaemon = true }
            }

        /** Clears inherited ProcessBuilder environment entries and adds the configured entries before startup. */
        public fun start(config: LocalProcessConfig): LocalProcessTransport {
            val builder = ProcessBuilder(listOf(config.executable) + config.arguments)
            builder.environment().clear()
            builder.environment().putAll(config.environment)
            config.workingDirectory?.let { builder.directory(it.toFile()) }
            val process =
                try {
                    builder.start()
                } catch (_: IOException) {
                    throw ProcessTransportException("Unable to start child process")
                } catch (_: SecurityException) {
                    throw ProcessTransportException("Unable to start child process")
                }
            return LocalProcessTransport(
                process,
                DiagnosticTail(config.stderrTailBytes),
                config.terminationGraceMillis,
                config.maxPendingReads,
                config.maxPendingWrites,
                config.maxReadBytes,
                config.maxWriteBytes,
            )
        }

        private fun checkRange(
            size: Int,
            offset: Int,
            length: Int,
        ) {
            if (offset < 0 || length < 0 || offset > size - length) {
                throw IndexOutOfBoundsException("Invalid byte range")
            }
        }
    }
}

private class OperationGate(
    private val maximum: Int,
) {
    private val inFlight =
        java.util.concurrent.atomic
            .AtomicInteger()

    fun tryAcquire(): Boolean {
        while (true) {
            val current = inFlight.get()
            if (current >= maximum) return false
            if (inFlight.compareAndSet(current, current + 1)) return true
        }
    }

    fun release() {
        check(inFlight.decrementAndGet() >= 0)
    }
}

private class DiagnosticTail(
    private val capacity: Int,
) {
    private val bytes = ByteArray(capacity)
    private var start = 0
    private var size = 0

    @Synchronized
    fun append(
        source: ByteArray,
        length: Int,
    ) {
        if (capacity == 0) return
        val skip = maxOf(0, length - capacity)
        for (index in skip until length) {
            val position = (start + size) % capacity
            bytes[position] = source[index]
            if (size < capacity) size++ else start = (start + 1) % capacity
        }
    }

    @Synchronized
    fun snapshot(): ByteArray = ByteArray(size) { bytes[(start + it) % capacity] }
}
