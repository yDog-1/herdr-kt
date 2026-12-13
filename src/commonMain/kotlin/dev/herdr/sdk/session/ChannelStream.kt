package dev.herdr.sdk.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject

internal object FrameKind {
    const val DATA: Int = 0
    const val CLOSE: Int = 2
}

/** One event of a logical channel stream. */
public sealed interface ChannelEvent {
    /** Stream bytes exactly as Core sent them, in wire order. */
    public class Data(
        public val bytes: ByteArray,
    ) : ChannelEvent

    /**
     * Core ended the channel. [reason] is null when the viewer asked to detach, because Core then
     * answers with an empty close.
     */
    public class Closed(
        public val reason: ChannelCloseReason?,
    ) : ChannelEvent
}

/** Why Core ended a channel stream, decoded from its close payload. */
public class ChannelCloseReason(
    public val reason: String?,
    public val exitCode: Int?,
    public val signal: Int?,
    public val finishedMs: ULong?,
    /** The whole close payload, including fields this SDK does not name yet. */
    public val payload: JsonObject,
)

/**
 * One logical framed channel: an attach stream, or any other channel a pinned reply names.
 *
 * Bytes arrive in wire order through [receive]. A stream the caller stops reading keeps buffering up
 * to [maxBufferedBytes], and one frame is always accepted, so a legal single frame larger than that
 * budget still arrives. Past the budget the stream ends with a [SessionException] rather than growing
 * without limit. Credit accounting is not part of this type yet.
 */
public class ChannelStream internal constructor(
    public val channel: UInt,
    private val session: HerdrSession,
    private val closeTimeoutMillis: Long,
    private val maxBufferedBytes: Int,
) {
    private val lock = Mutex()
    private val queued = ArrayDeque<ByteArray>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val confirmedClose = CompletableDeferred<Unit>()
    private var bufferedBytes = 0
    private var closeReason: ChannelCloseReason? = null

    @Volatile
    private var ended = false

    @Volatile
    private var detachStarted = false

    @Volatile
    private var terminalFailure: Throwable? = null

    /** The next event: data in wire order, then one [ChannelEvent.Closed] repeated. */
    public suspend fun receive(): ChannelEvent {
        while (true) {
            lock.withLock {
                terminalFailure?.let { throw it }
                val bytes = queued.removeFirstOrNull()
                if (bytes != null) {
                    bufferedBytes -= bytes.size
                    return ChannelEvent.Data(bytes)
                }
                if (ended) return ChannelEvent.Closed(closeReason)
            }
            signal.receive()
        }
    }

    /** Sends raw bytes as DATA on this channel, as terminal input or another stream's payload. */
    public suspend fun write(bytes: ByteArray) {
        terminalFailure?.let { throw it }
        if (lock.withLock { ended || detachStarted }) throw SessionException("Channel $channel is closed")
        session.writeChannelFrame(channel, FrameKind.DATA.toUByte(), bytes)
    }

    /**
     * Detaches: sends an empty CLOSE and returns once Core answers on the channel, bounded by the
     * session's request timeout. Core ends the stream with an empty close, so the last [receive]
     * reports a null reason. Calling it again, or after Core already closed the channel, returns
     * without sending another frame. A stream that already failed rethrows its failure.
     */
    @Suppress("TooGenericExceptionCaught")
    public suspend fun close() {
        terminalFailure?.let { throw it }
        val startDetach =
            lock.withLock {
                if (ended) return
                if (detachStarted) {
                    false
                } else {
                    detachStarted = true
                    true
                }
            }
        if (startDetach) sendDetachFrame()
        awaitConfirmedClose()
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun sendDetachFrame() {
        try {
            session.writeChannelFrame(channel, FrameKind.CLOSE.toUByte(), ByteArray(0))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            failWith(failure)
            throw failure
        }
    }

    private suspend fun awaitConfirmedClose() {
        try {
            withTimeout(closeTimeoutMillis) { confirmedClose.await() }
        } catch (error: TimeoutCancellationException) {
            val failure = SessionException("Core did not confirm the close of channel $channel", error)
            failWith(failure)
            throw failure
        }
    }

    /** Called by the receive loop for DATA on this channel; waits only for an O(1) queue handoff. */
    internal suspend fun deliverData(bytes: ByteArray) {
        val overflow =
            lock.withLock {
                if (ended) return
                if (queued.isNotEmpty() && bufferedBytes + bytes.size > maxBufferedBytes) {
                    true
                } else {
                    queued.addLast(bytes)
                    bufferedBytes += bytes.size
                    false
                }
            }
        if (overflow) {
            failWith(SessionException("Channel $channel exceeded its $maxBufferedBytes-byte buffer"))
        } else {
            signal.trySend(Unit)
        }
    }

    /** Called by the receive loop when Core closes this channel. */
    internal suspend fun deliverClose(reason: ChannelCloseReason?) {
        lock.withLock {
            if (ended) return
            ended = true
            closeReason = closeReason ?: reason
        }
        confirmedClose.complete(Unit)
        signal.trySend(Unit)
    }

    /** Called when the session ends, so no reader waits on a dead connection. */
    internal fun sessionEnded(cause: Throwable) {
        failWith(cause)
    }

    private fun failWith(cause: Throwable) {
        terminalFailure = cause
        ended = true
        confirmedClose.completeExceptionally(cause)
        signal.trySend(Unit)
    }
}
