package jp.ydog.herdr.kt.transport

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Configuration for a child process exposing the Herdr byte-stream protocol.
 *
 * [executable] and [arguments] select the child command. [environment] replaces the inherited variables,
 * and [workingDirectory] selects its working directory. [stderrTailBytes] bounds diagnostic output retained in memory.
 * [terminationGraceMillis] controls how long shutdown waits before forcing termination.
 * Read and write calls accept at most the configured bytes per operation; concurrent operation counts are bounded
 * and further calls are refused. Invalid configuration throws [IllegalArgumentException].
 */
public class LocalProcessConfig(
    /** Executable passed to the process builder, without shell parsing. */
    public val executable: String,
    arguments: List<String> = emptyList(),
    environment: Map<String, String> = emptyMap(),
    /** Child working directory. `null` inherits the current process directory. */
    public val workingDirectory: Path? = null,
    /** Maximum standard-error bytes retained. Zero disables retention. */
    public val stderrTailBytes: Int = DEFAULT_STDERR_TAIL_BYTES,
    /** Milliseconds to wait for normal termination before forcing it. */
    public val terminationGraceMillis: Long = DEFAULT_TERMINATION_GRACE_MILLIS,
    /** Maximum read calls allowed to be in progress or queued. */
    public val maxPendingReads: Int = DEFAULT_MAX_PENDING_READS,
    /** Maximum write calls allowed to be in progress or queued. */
    public val maxPendingWrites: Int = DEFAULT_MAX_PENDING_WRITES,
    /** Maximum bytes accepted by one read call. */
    public val maxReadBytes: Int = DEFAULT_MAX_READ_BYTES,
    /** Maximum bytes accepted by one write call. */
    public val maxWriteBytes: Int = DEFAULT_MAX_WRITE_BYTES,
) {
    /** Immutable copy of the arguments passed directly to the child. */
    public val arguments: List<String> = Collections.unmodifiableList(ArrayList(arguments))

    /** Immutable copy of the child environment. The process does not inherit the parent's variables. */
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

    /** Default settings and upper bounds for process I/O and shutdown. */
    public companion object {
        /** Default number of recent standard-error bytes retained. */
        public const val DEFAULT_STDERR_TAIL_BYTES: Int = TransportLimits.DEFAULT_STDERR_TAIL_BYTES

        /** Largest supported standard-error retention limit. */
        public const val MAX_STDERR_TAIL_BYTES: Int = TransportLimits.MAX_STDERR_TAIL_BYTES

        /** Default wait in milliseconds before forcible termination. */
        public const val DEFAULT_TERMINATION_GRACE_MILLIS: Long = TransportLimits.DEFAULT_TERMINATION_GRACE_MILLIS

        /** Largest supported termination wait in milliseconds. */
        public const val MAX_TERMINATION_GRACE_MILLIS: Long = TransportLimits.MAX_TERMINATION_GRACE_MILLIS

        /** Default number of concurrent or queued reads. */
        public const val DEFAULT_MAX_PENDING_READS: Int = TransportLimits.DEFAULT_MAX_PENDING_READS

        /** Default number of concurrent or queued writes. */
        public const val DEFAULT_MAX_PENDING_WRITES: Int = TransportLimits.DEFAULT_MAX_PENDING_WRITES

        /** Ceiling for either pending operation limit. */
        public const val MAX_PENDING_OPERATIONS: Int = TransportLimits.MAX_PENDING_OPERATIONS

        /** Default byte limit for one read. */
        public const val DEFAULT_MAX_READ_BYTES: Int = TransportLimits.DEFAULT_MAX_READ_BYTES

        /** Default byte limit for one write. */
        public const val DEFAULT_MAX_WRITE_BYTES: Int = TransportLimits.DEFAULT_MAX_WRITE_BYTES

        /** Ceiling for either per-call byte limit. */
        public const val MAX_IO_BYTES: Int = TransportLimits.MAX_IO_BYTES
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
    private val readExecutor = newTransportExecutor("process-read")
    private val writeExecutor = newTransportExecutor("process-write")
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
        checkByteRange(destination.size, offset, length)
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
        checkByteRange(source.size, offset, length)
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
                // Closing the pipes is always safe and lets a child that outlived termination release them;
                // the exception below still reports that the child did not exit.
                runCatching { output.close() }
                runCatching { input.close() }
                runCatching { process.errorStream.close() }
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
        awaitBlockingIo(
            executor,
            onFailure = { kind ->
                ProcessTransportException(
                    when (kind) {
                        BlockingIoFailure.IO -> "Child process I/O failed"
                        BlockingIoFailure.INTERRUPTED -> "Child process operation interrupted"
                        BlockingIoFailure.FAILED -> "Child process operation failed"
                        BlockingIoFailure.UNAVAILABLE -> "Child process I/O unavailable"
                    },
                )
            },
            onCancellation = ::terminateAfterCancellation,
            cancellationBarrier = cancellationBarrier,
            operation = operation,
        )

    private fun terminateAfterCancellation() {
        runCatching { close() }
    }

    /** Starts a process with its standard streams connected to the transport. */
    public companion object {
        private const val FORCE_WAIT_MILLIS = 5_000L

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
    }
}
