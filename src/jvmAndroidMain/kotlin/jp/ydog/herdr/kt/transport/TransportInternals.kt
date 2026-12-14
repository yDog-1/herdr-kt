package jp.ydog.herdr.kt.transport

import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.coroutines.resume

internal fun checkByteRange(
    size: Int,
    offset: Int,
    length: Int,
) {
    if (offset < 0 || length < 0 || offset > size - length) {
        throw IndexOutOfBoundsException("Invalid byte range")
    }
}

/** Creates the single worker thread that serializes one blocking I/O direction. */
internal fun newTransportExecutor(direction: String): ExecutorService =
    Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "herdr-$direction").apply { isDaemon = true }
    }

/** A suspending failure while a transport waits on a blocking I/O call. */
internal enum class BlockingIoFailure {
    IO,
    INTERRUPTED,
    FAILED,
    UNAVAILABLE,
}

/** Runs a blocking operation on [executor] and resumes the caller when it returns.
 *
 * A cancelled caller runs [onCancellation] and, when [cancellationBarrier] is not null, waits for the in-flight
 * operation to leave that lock before the cancellation completes, so a cancelled read cannot still write into the
 * caller's array. [onFailure] maps each failure kind to the transport's own exception type.
 */
internal suspend fun <T> awaitBlockingIo(
    executor: Executor,
    onFailure: (BlockingIoFailure) -> Throwable,
    onCancellation: () -> Unit,
    cancellationBarrier: Any? = null,
    operation: () -> T,
): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation {
            if (cancellationBarrier != null) synchronized(cancellationBarrier) {}
            onCancellation()
        }
        try {
            executor.execute {
                try {
                    continuation.resume(operation())
                } catch (_: java.io.IOException) {
                    continuation.resumeWith(Result.failure(onFailure(BlockingIoFailure.IO)))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    continuation.resumeWith(Result.failure(onFailure(BlockingIoFailure.INTERRUPTED)))
                } catch (_: Exception) {
                    continuation.resumeWith(Result.failure(onFailure(BlockingIoFailure.FAILED)))
                }
            }
        } catch (_: RejectedExecutionException) {
            continuation.resumeWith(Result.failure(onFailure(BlockingIoFailure.UNAVAILABLE)))
        }
    }

/** Admits at most [maximum] concurrent operations and rejects the rest without queueing. */
internal class OperationGate(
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

/** Keeps the most recent [capacity] diagnostic bytes and nothing else. */
internal class DiagnosticTail(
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
