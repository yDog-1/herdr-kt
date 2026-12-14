package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.events.CreatedEvent
import jp.ydog.herdr.kt.events.EventNotification
import jp.ydog.herdr.kt.events.EventSubscription
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.SubscriptionEnd
import jp.ydog.herdr.kt.events.SubscriptionEndedException
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val EVENT_READ_DEADLINE_MILLIS: Long = 10_000

/**
 * EVENT-02 against the pinned Core: a framed subscription leaves the connection free for calls, a
 * plain one carries notifications only and refuses calls, and a new session is how a caller
 * resynchronizes after the old connection ended.
 */
class EventsTerminationCoreInteropTest {
    @Test
    fun aFramedSubscriptionLeavesChannelZeroAnsweringCalls(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            val started = mutableListOf<String>()
            try {
                val subscription = Events.subscribe(session)
                val first = PinnedCoreAttach.run(session, "sleep 30")
                started += first
                subscription.awaitEvent { it is CreatedEvent && it.terminal == first }

                val status = ServerStatusRpc.status(session)
                assertTrue(status.pid > 0u, "a call beside the subscription must be answered")
                assertEquals("0.1.23", status.version)

                val second = PinnedCoreAttach.run(session, "sleep 30")
                started += second
                subscription.awaitEvent { it is CreatedEvent && it.terminal == second }
                assertTrue(session.isClosed.not(), "Core closed the whole session over the subscription")
            } finally {
                for (terminal in started) stop(session, terminal)
                session.close()
            }
        }

    @Test
    fun aPlainSubscriptionCarriesOnlyNotificationsAndRefusesCalls(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val subscriber = PinnedCoreAttach.connect(framed = false)
            val worker = PinnedCoreAttach.connect()
            var address: String? = null
            try {
                val subscription = Events.subscribe(subscriber)
                address = PinnedCoreAttach.run(worker, "sleep 30")
                subscription.awaitEvent { it is CreatedEvent && it.terminal == address }

                assertFailsWith<PlainSubscriptionOwnsConnectionException> { subscriber.call("terminal.list") }

                subscriber.close()
                val ended =
                    assertFailsWith<SubscriptionEndedException> {
                        withTimeout(EVENT_READ_DEADLINE_MILLIS) { subscription.receive() }
                    }
                assertIs<SubscriptionEnd.SessionEnded>(ended.end)
            } finally {
                subscriber.close()
                address?.let { stop(worker, it) }
                worker.close()
            }
        }

    @Test
    fun aNewSessionResynchronizesAfterTheOldConnectionEnded(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val first = PinnedCoreAttach.connect()
            lateinit var subscription: EventSubscription
            lateinit var kept: String
            try {
                subscription = Events.subscribe(first)
                kept = PinnedCoreAttach.run(first, "sleep 30")
                subscription.awaitEvent { it is CreatedEvent && it.terminal == kept }
            } finally {
                first.close()
            }

            val ended =
                assertFailsWith<SubscriptionEndedException> {
                    withTimeout(EVENT_READ_DEADLINE_MILLIS) { subscription.receive() }
                }
            assertIs<SubscriptionEnd.SessionEnded>(ended.end)

            val second = PinnedCoreAttach.connect()
            var added: String? = null
            try {
                val fresh = Events.subscribe(second)
                assertTrue(
                    fresh.snapshot.terminals.any { it.address == kept },
                    "the fresh snapshot must carry the terminal that outlived the old session",
                )
                added = PinnedCoreAttach.run(second, "sleep 30")
                val created = fresh.awaitEvent { it is CreatedEvent && it.terminal == added }
                val createdSeq = assertNotNull(created.seq)
                assertTrue(createdSeq > fresh.snapshot.seq, "the new snapshot orders the new events")
            } finally {
                added?.let { stop(second, it) }
                stop(second, kept)
                second.close()
            }
        }

    /** Ends a terminal this test started: a running terminal cannot be removed. */
    private suspend fun stop(
        session: HerdrSession,
        terminal: String,
    ) {
        runCatching { TerminalKillRpc.kill(session, terminal = terminal) }
        runCatching { TerminalRmRpc.rm(session, terminal = terminal) }
    }

    private suspend fun EventSubscription.awaitEvent(matches: (EventNotification) -> Boolean): EventNotification =
        withTimeout(EVENT_READ_DEADLINE_MILLIS) {
            while (true) {
                val notification = receive()
                if (matches(notification)) return@withTimeout notification
            }
            error("unreachable")
        }
}
