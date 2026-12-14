package jp.ydog.herdr.kt.events

import jp.ydog.herdr.kt.session.ChannelCloseReason
import jp.ydog.herdr.kt.session.SessionException

/**
 * Why an [EventSubscription] ended, so a caller can tell "this subscription is over" from "this
 * notification was malformed" and decide whether to resubscribe.
 *
 * A subscription ends in exactly two ways. Core closes the notification channel it opened, or the
 * connection ends. Neither is a loss the SDK repairs by itself: the pinned contract restarts `seq`
 * with each Core process and has the client take a fresh snapshot after reconnecting, so a caller
 * that wants events again connects a new session and subscribes again.
 */
public sealed interface SubscriptionEnd {
    /**
     * Core closed the subscription's channel. [reason] is Core's close payload, or null when Core
     * sent an empty close, which it does when it answers this SDK's own detach.
     */
    public class ClosedByCore(
        /** Decoded close payload, or `null` for an empty close. */
        public val reason: ChannelCloseReason?,
    ) : SubscriptionEnd

    /**
     * The connection ended, so no further notification can arrive. [cause] is the failure that
     * ended the session.
     */
    public class SessionEnded(
        /** Failure that ended the connection. */
        public val cause: Throwable,
    ) : SubscriptionEnd
}

/**
 * No further notification can arrive on this subscription. [end] says which of the two endings
 * happened; [EventSubscription.receive] keeps throwing an exception carrying the same end.
 *
 * Reconnect and subscribe again for events after this. A subscription never resynchronizes itself:
 * the pinned contract has `seq` restart with each Core process, and only a new `events.subscribe`
 * reply carries the fresh snapshot.
 */
public class SubscriptionEndedException(
    /** Distinguishes a closed channel from a lost session. */
    public val end: SubscriptionEnd,
    cause: Throwable? = null,
) : SessionException(describe(end), cause)

private fun describe(end: SubscriptionEnd): String =
    when (end) {
        is SubscriptionEnd.ClosedByCore -> {
            val reason = end.reason?.reason
            if (reason == null) {
                "Core closed the event subscription channel"
            } else {
                "Core closed the event subscription channel: $reason"
            }
        }

        is SubscriptionEnd.SessionEnded -> {
            "The session ended, so the event subscription is over; reconnect and subscribe again"
        }
    }
