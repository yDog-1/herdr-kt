package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.rpc.generated.Display
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.encodeDisplay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject

private const val LOW_BYTE_MASK: Int = 0xff
private const val BITS_PER_BYTE: Int = 8
private const val DISPLAY_CELL_VALUES: Int = 2

internal object FrameKind {
    const val DATA: Int = 0
    const val CREDIT: Int = 1
    const val CLOSE: Int = 2
    const val RESIZE: Int = 3
    const val FOCUS: Int = 4
    const val FACTS: Int = 5
    const val AUTOMATIC_INPUT: Int = 6
}

/** One event of a logical channel stream. */
public sealed interface ChannelEvent {
    /** Stream bytes exactly as Core sent them, in wire order. */
    public class Data(
        /** The bytes in one DATA frame, without the frame header. */
        public val bytes: ByteArray,
    ) : ChannelEvent

    /**
     * Core announced the terminal's grid: [cols] and [rows] in cells. Core sends it only when
     * `terminal.attach` confirmed `resize_notifications: true` for that stream; if the reply said
     * false, track the size another way, because no replacement paints are injected. A confirmed
     * observer applies it before the repaint that follows, so handle it before the next
     * [ChannelEvent.Data]. RESIZE does not consume output credit.
     */
    public class Resize(
        /** Grid width in character cells. */
        public val cols: UShort,
        /** Grid height in character cells. */
        public val rows: UShort,
    ) : ChannelEvent

    /**
     * Core ended the channel. [reason] is null when the viewer asked to detach, because Core then
     * answers with an empty close.
     */
    public class Closed(
        /** Decoded close payload, or `null` for an empty close. */
        public val reason: ChannelCloseReason?,
    ) : ChannelEvent
}

/** Why Core ended a channel stream, decoded from its close payload. */
public class ChannelCloseReason(
    /** Core's reported reason, or `null` if it did not supply one. */
    public val reason: String?,
    /** Program exit code when supplied by Core. */
    public val exitCode: Int?,
    /** Terminating signal number when supplied by Core. */
    public val signal: Int?,
    /** Completion timestamp in milliseconds, when supplied by Core. */
    public val finishedMs: ULong?,
    /** The whole close payload, including fields this SDK does not name yet. */
    public val payload: JsonObject,
)

/**
 * One logical framed channel: an attach stream, or any other channel a pinned reply names.
 *
 * Events arrive in wire order through [receive]: [ChannelEvent.Data], [ChannelEvent.Resize] between
 * data when Core announces a grid, and one repeated [ChannelEvent.Closed] at the end. A stream the
 * caller stops reading keeps buffering up to [maxBufferedBytes], and one DATA frame is always
 * accepted even when it alone is larger, so a legal frame is never lost. Past the budget the stream
 * ends with a [SessionException] rather than growing without limit. A grid announcement carries no
 * output and takes none of that budget, so consecutive announcements a caller has not read coalesce
 * to the latest grid instead of queueing one event per frame.
 *
 * Credit follows consumption: the bytes of each [ChannelEvent.Data] that [receive] hands over are
 * credited back to Core on this channel, so a caller that keeps reading is never stopped at Core's
 * starting 256 KiB window. A caller that stops reading grants nothing, so Core holds at most that window in flight and
 * this stream buffers at most that much. A grid announcement and a close carry no output and are
 * never credited, and neither is data drained after Core closed the channel.
 */
@Suppress("TooManyFunctions")
public class ChannelStream internal constructor(
    /** Nonzero channel number named by Core in the stream-opening reply. */
    public val channel: UInt,
    private val session: HerdrSession,
    private val closeTimeoutMillis: Long,
    private val maxBufferedBytes: Int,
    private val automaticInput: Boolean,
) {
    private val lock = Mutex()
    private val queued = ArrayDeque<ChannelEvent>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val confirmedClose = CompletableDeferred<Unit>()

    @Volatile
    private var bufferedBytes = 0
    private var coreClose: ChannelEvent.Closed? = null

    @Volatile
    private var detachStarted = false

    @Volatile
    private var terminalFailure: Throwable? = null

    private val ended: Boolean
        get() = coreClose != null || terminalFailure != null

    /**
     * The next event in wire order: data, a grid announcement, and then one [ChannelEvent.Closed]
     * repeated. Handing over data writes a CREDIT frame on this channel, so this call is a write as
     * well as a read; the write completes even if the caller is cancelled during it. A credit write
     * that fails ends the session, so a caller never goes on reading from a stream Core was not
     * credited for.
     */
    public suspend fun receive(): ChannelEvent {
        while (true) {
            var next: ChannelEvent? = null
            var consumed = 0
            lock.withLock {
                terminalFailure?.let { throw it }
                val event = queued.removeFirstOrNull()
                when {
                    event is ChannelEvent.Data -> {
                        bufferedBytes -= event.bytes.size
                        // Credit is what a closed channel no longer needs; Core has dropped the stream.
                        if (!ended) consumed = event.bytes.size
                        next = event
                    }

                    event != null -> {
                        next = event
                    }

                    else -> {
                        next = coreClose
                    }
                }
            }
            val event = next
            if (event != null) {
                if (consumed > 0) session.creditChannel(channel, consumed)
                return event
            }
            signal.receive()
        }
    }

    /** Bytes queued for a caller that has not read them yet, the quantity the credit rule bounds. */
    internal val bufferedByteCount: Int
        get() = bufferedBytes

    /**
     * Sends raw bytes as DATA on this channel, as human terminal input or another stream's payload.
     * A person's keys count as activity: Core gives this viewer size and display ownership, resets
     * the quiet period before an agent may type, and forwards the bytes to the program.
     */
    public suspend fun write(bytes: ByteArray) {
        sendFrame(FrameKind.DATA, bytes)
    }

    /**
     * Sends bytes a terminal engine generated in answer to the program, such as a DA, color, cell
     * size, in-band resize (mode 2048), kitty graphics, or XTGETTCAP reply. These are not a person's
     * keys: Core forwards them to the program unchanged, duplicates from several viewers included,
     * without touching size or display ownership and without resetting the quiet period. The SDK
     * neither inspects nor deduplicates them, and it does not wait for a whole sequence: arbitrary
     * splits are valid.
     *
     * Sent as AUTOMATIC_INPUT only on an attach stream whose `hello.features` advertised
     * `automatic_input` and whose attach reply confirmed `automatic_input: true`. Any other stream
     * sends DATA, the legacy behavior every Core accepts, because an older Core ignores a kind-6
     * frame and loses the reply. Core drops automatic input from an observing viewer, so a reply
     * sent on an `observe` stream never reaches the program. Like [write], it fails with
     * [SessionException] once the channel has ended.
     */
    public suspend fun writeAutomaticInput(bytes: ByteArray) {
        sendFrame(if (automaticInput) FrameKind.AUTOMATIC_INPUT else FrameKind.DATA, bytes)
    }

    /**
     * Sends RESIZE for a terminal grid in cells. Core applies it, and gives this viewer size
     * ownership, only for a non-observing viewer; on an observing stream it changes nothing. Zero
     * cells leave the grid unchanged while still counting as viewer activity.
     */
    public suspend fun resize(
        cols: UShort,
        rows: UShort,
    ) {
        sendFrame(
            FrameKind.RESIZE,
            byteArrayOf(
                (cols.toInt() and LOW_BYTE_MASK).toByte(),
                (cols.toInt() shr BITS_PER_BYTE).toByte(),
                (rows.toInt() and LOW_BYTE_MASK).toByte(),
                (rows.toInt() shr BITS_PER_BYTE).toByte(),
            ),
        )
    }

    /**
     * Sends FOCUS: [gained] true when this viewer gained focus, false when it lost it. Core counts
     * the gain as activity and forwards it to a program that reports focus changes.
     */
    public suspend fun focus(gained: Boolean) {
        sendFrame(FrameKind.FOCUS, byteArrayOf(if (gained) 1 else 0))
    }

    /**
     * Sends FACTS: this viewer's own display, so Core can answer the program's display queries. Core
     * ignores a color that is not `#rrggbb` and drops a frame whose JSON it cannot parse.
     */
    public suspend fun displayFacts(facts: Display) {
        requireDisplayCell(facts.cell)
        sendFrame(FrameKind.FACTS, encodeDisplay(facts).toString().encodeToByteArray())
    }

    private fun requireDisplayCell(cell: OptionalNullable<List<UInt>>) {
        if (cell is OptionalNullable.Value) {
            require(cell.value.size == DISPLAY_CELL_VALUES) { "Display.cell must hold a width and a height" }
        }
    }

    private suspend fun sendFrame(
        kind: Int,
        payload: ByteArray,
    ) {
        lock.withLock {
            terminalFailure?.let { throw it }
            if (coreClose != null || detachStarted) throw SessionException("Channel $channel is closed")
        }
        session.writeChannelFrame(channel, kind.toUByte(), payload)
    }

    /**
     * Detaches: sends an empty CLOSE and returns once Core answers on the channel, bounded by the
     * session's request timeout. Core ends the stream with an empty close, so the last [receive]
     * reports a null reason. Calling it again, or after Core already closed the channel, returns
     * without sending another frame. A stream that already failed rethrows its failure.
     */
    @Suppress("TooGenericExceptionCaught")
    public suspend fun close() {
        val startDetach =
            lock.withLock {
                terminalFailure?.let { throw it }
                if (coreClose != null) return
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
                if (bufferedBytes > 0 && bufferedBytes + bytes.size > maxBufferedBytes) {
                    true
                } else {
                    queued.addLast(ChannelEvent.Data(bytes))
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

    /**
     * Called by the receive loop for RESIZE on this channel; it never counts toward the byte budget.
     * A grid supersedes an unread grid, so a Core that keeps announcing keeps one pending event and
     * not one per frame; a grid that follows queued output stays behind it in wire order.
     */
    internal suspend fun deliverResize(
        cols: UShort,
        rows: UShort,
    ) {
        lock.withLock {
            if (ended) return
            if (queued.lastOrNull() is ChannelEvent.Resize) queued.removeLast()
            queued.addLast(ChannelEvent.Resize(cols, rows))
        }
        signal.trySend(Unit)
    }

    /** Called by the receive loop when Core closes this channel. */
    internal suspend fun deliverClose(reason: ChannelCloseReason?) {
        lock.withLock {
            if (ended) return
            coreClose = ChannelEvent.Closed(reason)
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
        confirmedClose.completeExceptionally(cause)
        signal.trySend(Unit)
    }
}
