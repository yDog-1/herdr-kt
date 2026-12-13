package dev.herdr.sdk.events

import dev.herdr.sdk.protocol.JsonLineCodec
import dev.herdr.sdk.protocol.JsonLineException
import dev.herdr.sdk.protocol.JsonLineLimits
import dev.herdr.sdk.rpc.generated.EventsSubscribeRpc
import dev.herdr.sdk.rpc.generated.Optional
import dev.herdr.sdk.rpc.generated.OptionalNullable
import dev.herdr.sdk.session.ChannelEvent
import dev.herdr.sdk.session.ChannelStream
import dev.herdr.sdk.session.HerdrSession
import dev.herdr.sdk.session.SessionException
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
 * notification queue and fails the session when a caller lets it fill, so read a plain subscription
 * as it arrives.
 */
public class EventSubscription internal constructor(
    private val source: NotificationSource,
    private val closeAction: (suspend () -> Unit)?,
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
     * @throws SessionException when Core sends a malformed notification, closes the subscription
     * channel, or the session ends. Reconnect and subscribe again after a closed channel; the SDK
     * does not resynchronize a subscription by itself.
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
     * another frame. On a plain-mode connection there is no channel to close, and the subscription
     * ends with the connection instead.
     */
    public suspend fun close() {
        closeAction?.invoke()
    }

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
 * no other RPC may use that channel, and credit is granted for every notification read, so a
 * subscription keeps receiving past Core's starting 256 KiB window. In plain mode the connection
 * then carries notifications only, and no framed call survives it; the subscription reads them
 * through the session's notification queue.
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
     * @throws dev.herdr.sdk.session.RpcException when Core rejects the filter, such as an unknown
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
            EventSubscription(SessionNotificationSource(session), closeAction = null, initialSnapshot = snapshot)
        } else {
            val stream =
                session.stream(channel)
                    ?: throw SessionException("The session did not register event channel $channel")
            EventSubscription(
                ChannelNotificationSource(stream, session, session.jsonLineLimits),
                closeAction = stream::close,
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

/** Reads JSON lines Core sends on the subscription's framed channel, and credits what it read. */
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
            when (val event = channel.receive()) {
                is ChannelEvent.Data -> read(event.bytes)
                is ChannelEvent.Resize -> Unit
                is ChannelEvent.Closed -> throw SessionException("Core closed the event subscription channel")
            }
        }
    }

    private suspend fun read(bytes: ByteArray) {
        session.creditChannel(channel.channel, bytes.size)
        feed(bytes)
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
    override suspend fun next(): JsonObject = session.receiveNotification()
}
