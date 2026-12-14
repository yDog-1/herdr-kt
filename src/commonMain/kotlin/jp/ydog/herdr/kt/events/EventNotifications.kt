package jp.ydog.herdr.kt.events

import jp.ydog.herdr.kt.rpc.generated.Foreground
import jp.ydog.herdr.kt.rpc.generated.Status
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.session.SessionException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The matching terminals and sequence Core had when a subscription started or fell behind. */
public data class EventSnapshot(
    /** Events with a greater sequence follow this snapshot. */
    public val seq: ULong,
    /** The terminals that matched the subscription filter. */
    public val terminals: List<Terminal>,
)

/**
 * One message an `events.subscribe` connection carries: an `event`, `heartbeat`, or `missed`
 * notification, or a method this SDK does not name yet.
 *
 * Every variant keeps [params] exactly as Core sent them, so a field this SDK does not model yet is
 * still read into the caller's hands.
 */
public sealed interface EventNotification {
    /** The JSON-RPC params as sent: an object, an array, or null when omitted. */
    public val params: JsonElement?

    /** The sequence this notification carries, or null when absent or unrecognized. */
    public val seq: ULong?
}

/**
 * A fact change about one terminal, from Core `schema/README.md`'s Events table.
 *
 * A terminal on a machine this core added is named by its address from here, as in `rohan/t7`.
 * Core sets no separate machine field on a terminal event at the pin.
 */
public sealed interface TerminalEventNotification : EventNotification {
    override val params: JsonObject

    /** The terminal's address here, such as `t7` or `rohan/t7`. */
    public val terminal: String
}

/**
 * A terminal record to add, or to replace when it arrives again. Core sends `created` a second time
 * for a terminal that already exists here when a machine's line comes back and its record changed.
 */
public data class CreatedEvent(
    override val seq: ULong,
    override val terminal: String,
    /** The whole terminal record, as `terminal.get` would return it. */
    public val record: Terminal,
    override val params: JsonObject,
) : TerminalEventNotification

/** A kept terminal's program was lost and its new shell has not started yet. */
public data class LostEvent(
    override val seq: ULong,
    override val terminal: String,
    /** Reason Core reported for losing the terminal, if supplied. */
    public val reason: String?,
    /** Program exit code, if Core reported one. */
    public val exitCode: Int?,
    /** Terminating signal number, if Core reported one. */
    public val signal: Int?,
    /** Completion timestamp in milliseconds, if Core reported one. */
    public val finishedMs: ULong?,
    override val params: JsonObject,
) : TerminalEventNotification

/** A kept terminal got a new shell: replace the record and reattach to it. */
public data class RestartedEvent(
    override val seq: ULong,
    override val terminal: String,
    /** The whole terminal record for the new shell. */
    public val record: Terminal,
    override val params: JsonObject,
) : TerminalEventNotification

/** Whether a live terminal restarts as a shell after loss. */
public data class KeepEvent(
    override val seq: ULong,
    override val terminal: String,
    /** Whether Core is to retain the terminal after the program exits. */
    public val keep: Boolean,
    override val params: JsonObject,
) : TerminalEventNotification

/** A terminal's program ended. */
public data class FinishedEvent(
    override val seq: ULong,
    override val terminal: String,
    /** Reason Core reported for program completion, if supplied. */
    public val reason: String?,
    /** Exit code for a normal exit, if supplied. */
    public val exitCode: Int?,
    /** Terminating signal number, if supplied. */
    public val signal: Int?,
    /** Completion timestamp in milliseconds, if supplied. */
    public val finishedMs: ULong?,
    override val params: JsonObject,
) : TerminalEventNotification

/** A terminal record was removed. */
public data class RemovedEvent(
    override val seq: ULong,
    override val terminal: String,
    override val params: JsonObject,
) : TerminalEventNotification

/** A terminal's 7501 status facts changed. */
public data class StatusEvent(
    override val seq: ULong,
    override val terminal: String,
    /** The root record, or null when it was cleared. */
    public val status: Status?,
    /** Every other 7501 record by its id. */
    public val records: Map<String, Status>,
    /** Whether the program ever reported a status. */
    public val reported: Boolean,
    /** When the root state last changed, in epoch milliseconds, when Core sent it. */
    public val statusMs: ULong?,
    override val params: JsonObject,
) : TerminalEventNotification

/** A turn ended: the counter moved and reports the word it ended on. */
public data class TurnEvent(
    override val seq: ULong,
    override val terminal: String,
    /** Turn counter reported by Core. */
    public val turn: ULong,
    /** The root status word the turn ended on, or null when there was none. */
    public val state: String?,
    override val params: JsonObject,
) : TerminalEventNotification

/** A terminal's title changed. */
public data class TitleEvent(
    override val seq: ULong,
    override val terminal: String,
    /** New terminal title. */
    public val title: String,
    override val params: JsonObject,
) : TerminalEventNotification

/** A terminal's labels changed. */
public data class LabelsEvent(
    override val seq: ULong,
    override val terminal: String,
    /** All labels now. A label filter drops a terminal that no longer matches, after this event. */
    public val labels: Map<String, String>,
    /**
     * The whole record, sent only when the terminal newly matches this subscription's filter, as a
     * signal to add it. Null otherwise.
     */
    public val record: Terminal?,
    override val params: JsonObject,
) : TerminalEventNotification

/** A terminal's grid changed size. */
public data class SizeEvent(
    override val seq: ULong,
    override val terminal: String,
    /** Grid width in character cells. */
    public val cols: UShort,
    /** Grid height in character cells. */
    public val rows: UShort,
    override val params: JsonObject,
) : TerminalEventNotification

/** The process running in a terminal changed, or there is none. */
public data class ForegroundEvent(
    override val seq: ULong,
    override val terminal: String,
    /** What runs in the terminal now, or null when nothing does. */
    public val foreground: Foreground?,
    override val params: JsonObject,
) : TerminalEventNotification

/** A document changed. The event carries no value; call `doc.get` to read it. */
public data class DocEvent(
    override val seq: ULong,
    /** The machine that owns the document, when it is another core; otherwise null. */
    public val machine: String?,
    /** Name of the changed document. */
    public val name: String,
    /** Version of the document after the change. */
    public val version: ULong,
    override val params: JsonObject,
) : EventNotification

/** An event type this SDK does not name yet, kept whole so a caller can still read it. */
public data class UnknownEvent(
    /** The `type` value Core sent, such as a type added after this SDK was built. */
    public val type: String,
    override val seq: ULong,
    /** Terminal ID when included in the unrecognized event. */
    public val terminal: String?,
    /** Machine name when included in the unrecognized event. */
    public val machine: String?,
    /** The event's `data`, or null when Core sent none. */
    public val data: JsonElement?,
    override val params: JsonObject,
) : EventNotification

/** An event-stream keepalive carrying Core's current sequence. */
public data class HeartbeatNotification(
    override val seq: ULong,
    override val params: JsonObject,
) : EventNotification

/**
 * The subscriber fell behind: this snapshot replaces the terminals, and any event whose sequence is
 * not above [snapshot]'s is stale and already dropped by [EventSubscription].
 */
public data class MissedNotification(
    override val seq: ULong,
    /** Replacement terminal snapshot. It does not include documents. */
    public val snapshot: EventSnapshot,
    override val params: JsonObject,
) : EventNotification

/** A notification method this SDK does not name yet, kept whole. */
public data class UnknownNotification(
    /** Unrecognized JSON-RPC notification method name. */
    public val method: String,
    /** A readable unsigned `seq` field, if present. Unknown methods do not order events. */
    override val seq: ULong?,
    override val params: JsonElement?,
) : EventNotification
