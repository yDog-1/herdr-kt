package jp.ydog.herdr.kt.events

import jp.ydog.herdr.kt.protocol.JsonLineCodec
import jp.ydog.herdr.kt.protocol.JsonLineException
import jp.ydog.herdr.kt.protocol.JsonLineLimits
import jp.ydog.herdr.kt.rpc.generated.EventsSubscribeRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.PlainSubscriptionOwnsConnectionException
import jp.ydog.herdr.kt.session.SessionException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** One source of JSON-RPC notification envelopes, in wire order. */
internal fun interface NotificationSource {
    suspend fun next(): JsonObject
}

/**
 * A live `events.subscribe` connection: the initial [snapshot], then every matching fact change in
 * order, heartbeat, and missed snapshot Core sends.
 *
 * Get one from [Events.subscribe]. [receive] returns notifications in wire order, drops an event
 * whose sequence is not above the last applied snapshot or notification (the contract's stale-event
 * rule), and keeps a type or method this SDK does not name yet as [UnknownEvent] or
 * [UnknownNotification]. This type owns no coroutine: the session's own reader feeds it.
 *
 * A caller that stops receiving is bounded, not queued forever. On a framed subscription, withheld
 * credit stops Core once the starting window is spent. On a plain one, the session holds a bounded
 * notification queue and ends the subscription when a caller lets it fill, so read a plain
 * subscription as it arrives.
 *
 * The subscription ends when Core closes its channel or the connection ends. [receive] then throws
 * a [SubscriptionEndedException] carrying the [SubscriptionEnd]. A subscription never resynchronizes
 * itself: the pinned contract restarts `seq` with each Core process and has the client take a fresh
 * snapshot after reconnecting, so connect a new session and subscribe again.
 */
public class EventSubscription internal constructor(
    private val source: NotificationSource,
    private val closeAction: (suspend () -> Unit)?,
    private val sessionClosed: () -> Boolean,
    initialSnapshot: EventSnapshot,
) {
    private val decoder = EventNotificationDecoder()
    private val receiveLock = Mutex()

    @Volatile
    private var currentSnapshot = initialSnapshot
    private var floor = initialSnapshot.seq

    /** The latest snapshot: the initial one until a [MissedNotification] replaces it. */
    public val snapshot: EventSnapshot
        get() = currentSnapshot

    /**
     * Waits for the next notification: an event, a heartbeat, a missed snapshot, or an unknown
     * method. Events at or below the applied sequence are consumed here, not returned.
     *
     * @throws SubscriptionEndedException when Core closes the subscription channel or the session
     * ends, with the reason and, for a lost connection, the failure that ended it. Reconnect and
     * subscribe again for a fresh snapshot; the SDK does not resynchronize a subscription by itself.
     * @throws SessionException when this subscription's own read fails and the session stays open: a
     * known event missing a pinned field, or an event line over the session's limit on a framed
     * channel. A malformed JSON-RPC envelope or an oversized plain-mode line ends the session
     * instead, and surfaces as a [SubscriptionEndedException] like any other session end.
     *
     * The pin reports lost events as a [MissedNotification], not as a failure, so handle that
     * notification before reading a failure as lost events.
     */
    public suspend fun receive(): EventNotification = receiveLock.withLock { nextAccepted() }

    private suspend fun nextAccepted(): EventNotification {
        while (true) {
            val notification = decoder.decode(source.next())
            if (accept(notification)) return notification
        }
    }

    /**
     * Ends a framed subscription: sends an empty CLOSE on the event channel and returns once Core
     * answers. Calling it again, or after Core already closed the channel, returns without sending
     * another frame. The events contract has no plain-mode unsubscribe and Core ties the
     * subscription to its connection, so a plain subscription has nothing to send: this throws
     * [PlainSubscriptionOwnsConnectionException] rather than returning as if the subscription were
     * over. Close the session instead. Once the session has ended, a subscription of either mode has
     * nothing left to close, and this returns without rethrowing the failure that ended the session.
     */
    public suspend fun close() {
        if (sessionClosed()) return
        val action = closeAction ?: throw plainCloseUnsupported()
        action()
    }

    private fun plainCloseUnsupported(): PlainSubscriptionOwnsConnectionException =
        PlainSubscriptionOwnsConnectionException(
            "A plain-mode events subscription has no channel to close and no unsubscribe; " +
                "close the session, which ends the subscription with its connection.",
        )

    /**
     * Whether [notification] reaches the caller. A heartbeat and a missed snapshot always do, an
     * event only when its sequence is above the applied one, and a method this SDK does not name
     * orders nothing whatever `seq` it carries.
     */
    private fun accept(notification: EventNotification): Boolean =
        when (notification) {
            is HeartbeatNotification -> acceptHeartbeat(notification)
            is MissedNotification -> acceptMissed(notification)
            is UnknownNotification -> true
            else -> acceptSequenced(notification.seq)
        }

    /** Plain Core may send a heartbeat before an already queued event, so only framed ones order. */
    private fun acceptHeartbeat(heartbeat: HeartbeatNotification): Boolean {
        if (closeAction != null) raiseFloor(heartbeat.seq)
        return true
    }

    private fun acceptMissed(missed: MissedNotification): Boolean {
        currentSnapshot = missed.snapshot
        floor = missed.snapshot.seq
        return true
    }

    private fun acceptSequenced(seq: ULong?): Boolean {
        val value = seq ?: return true
        val fresh = value > floor
        if (fresh) floor = value
        return fresh
    }

    private fun raiseFloor(seq: ULong) {
        if (seq > floor) floor = seq
    }
}

/**
 * The pinned `events.subscribe` call, with its result typed by the generated binding.
 *
 * Prefer framed mode. In framed mode the reply names an event channel and this session routes it:
 * no other RPC may use that channel, credit is granted for every notification read, so a
 * subscription keeps receiving past Core's starting 256 KiB window, and calls on channel 0 keep
 * working beside it. In plain mode the connection then carries notifications only: the
 * subscription reads them through the session's notification queue, and the session refuses every
 * later call with [PlainSubscriptionOwnsConnectionException] instead of sending one Core would
 * discard.
 */
public object Events {
    /**
     * Subscribes to terminal facts and documents, and returns the snapshot that just preceded them.
     *
     * @param session a connection that has completed its hello negotiation.
     * @param terminal only this terminal, by address here.
     * @param childrenOf only children of this terminal.
     * @param labels only terminals carrying all of these labels.
     * @param docs documents by name, or by prefix when the name ends in `*`. Naming documents alone
     * yields an empty terminal snapshot; naming documents and a terminal hears both.
     * @throws jp.ydog.herdr.kt.session.RpcException when Core rejects the filter, such as an unknown
     * terminal or machine (`not_found`, `machine_unknown`).
     * @throws SessionException when the reply does not match the pinned contract, or a framed reply
     * names a channel the session did not register.
     */
    public suspend fun subscribe(
        session: HerdrSession,
        terminal: String? = null,
        childrenOf: String? = null,
        labels: Map<String, String> = emptyMap(),
        docs: List<String> = emptyList(),
    ): EventSubscription {
        val reply =
            EventsSubscribeRpc.subscribe(
                session,
                childrenOf = childrenOf.orOmittedNullable(),
                docs = docs.orOmitted(),
                labels = labels.orOmitted(),
                terminal = terminal.orOmittedNullable(),
            )
        val snapshot = EventSnapshot(reply.seq, reply.terminals)
        val channel = (reply.channel as? OptionalNullable.Value)?.value
        return if (channel == null) {
            EventSubscription(
                SessionNotificationSource(session),
                closeAction = null,
                sessionClosed = session::isClosed,
                initialSnapshot = snapshot,
            )
        } else {
            val stream =
                session.stream(channel)
                    ?: throw SessionException("The session did not register event channel $channel")
            EventSubscription(
                ChannelNotificationSource(stream, session, session.jsonLineLimits),
                closeAction = stream::close,
                sessionClosed = session::isClosed,
                initialSnapshot = snapshot,
            )
        }
    }
}

private fun <T> T?.orOmittedNullable(): OptionalNullable<T> =
    when (this) {
        null -> OptionalNullable.Omitted
        else -> OptionalNullable.Value(this)
    }

private fun <T> List<T>.orOmitted(): Optional<List<T>> = if (isEmpty()) Optional.Omitted else Optional.Value(this)

private fun <K, V> Map<K, V>.orOmitted(): Optional<Map<K, V>> =
    if (isEmpty()) {
        Optional.Omitted
    } else {
        Optional.Value(this)
    }

/** Reads JSON lines Core sends on the subscription's framed channel; the stream credits what it read. */
private class ChannelNotificationSource(
    private val channel: ChannelStream,
    private val session: HerdrSession,
    limits: JsonLineLimits,
) : NotificationSource {
    private val codec = JsonLineCodec(limits)
    private val lines = ArrayDeque<String>()

    override suspend fun next(): JsonObject {
        while (true) {
            lines.removeFirstOrNull()?.let { return parse(it) }
            val event =
                try {
                    channel.receive()
                } catch (failure: SessionException) {
                    throw endedIfSessionOver(session, failure)
                }
            when (event) {
                is ChannelEvent.Data -> feed(event.bytes)
                is ChannelEvent.Resize -> Unit
                is ChannelEvent.Closed -> throw SubscriptionEndedException(SubscriptionEnd.ClosedByCore(event.reason))
            }
        }
    }

    /** Splits the frame into JSON lines under the session's line limit, as a session error when it cannot. */
    private fun feed(bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            val read =
                try {
                    codec.feed(bytes, offset, bytes.size - offset)
                } catch (error: JsonLineException) {
                    throw SessionException("Core sent an event notification over the line limit", error)
                }
            offset += read.bytesConsumed
            read.message?.let(lines::addLast)
        }
    }

    private fun parse(line: String): JsonObject =
        try {
            Json.parseToJsonElement(line).jsonObject
        } catch (error: IllegalArgumentException) {
            throw SessionException("Core sent an unreadable event notification", error)
        }
}

/** Reads the notifications a plain-mode connection carries after `events.subscribe`. */
private class SessionNotificationSource(
    private val session: HerdrSession,
) : NotificationSource {
    override suspend fun next(): JsonObject =
        try {
            session.receiveNotification()
        } catch (failure: SessionException) {
            throw endedIfSessionOver(session, failure)
        }
}

/**
 * Turns the session's own failure into the ending a caller can act on, and leaves every other
 * failure as it is: a malformed line or an over-full stream buffer is not the subscription ending.
 */
private fun endedIfSessionOver(
    session: HerdrSession,
    failure: SessionException,
): SessionException =
    if (session.isClosed) {
        SubscriptionEndedException(SubscriptionEnd.SessionEnded(session.closeCause ?: failure), failure)
    } else {
        failure
    }
