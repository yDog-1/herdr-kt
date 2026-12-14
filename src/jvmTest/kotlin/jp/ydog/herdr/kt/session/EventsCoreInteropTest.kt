package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.events.CreatedEvent
import jp.ydog.herdr.kt.events.DocEvent
import jp.ydog.herdr.kt.events.EventNotification
import jp.ydog.herdr.kt.events.EventSubscription
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.FinishedEvent
import jp.ydog.herdr.kt.events.HeartbeatNotification
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val EVENT_READ_DEADLINE_MILLIS: Long = 10_000

/** The heartbeat interval the pinned Core uses when `HC_HEARTBEAT_MS` is unset. */
private const val HEARTBEAT_DEADLINE_MILLIS: Long = 25_000

class EventsCoreInteropTest {
    @Test
    fun heartbeatCarriesTheCurrentSequence(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            try {
                val subscription = Events.subscribe(session)
                val address = PinnedCoreAttach.run(session, "sleep 30")
                val created =
                    assertIs<CreatedEvent>(
                        subscription.awaitEvent { it is CreatedEvent && it.terminal == address },
                    )
                val heartbeat =
                    assertIs<HeartbeatNotification>(
                        subscription.awaitEvent(HEARTBEAT_DEADLINE_MILLIS) { it is HeartbeatNotification },
                    )
                assertTrue(
                    heartbeat.seq >= created.seq,
                    "heartbeat ${heartbeat.seq} is below the delivered event ${created.seq}",
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun documentSubscriptionHasAnEmptySnapshotAndHearsDocumentChanges(): Unit =
        runBlocking {
            PinnedCoreAttach.requireIsolatedRun()
            val session = PinnedCoreAttach.connect()
            try {
                val subscription = Events.subscribe(session, docs = listOf("events-doc"))
                assertTrue(subscription.snapshot.terminals.isEmpty(), "a document-only snapshot has no terminals")
                DocSetRpc.set(session, name = "events-doc", value = JsonPrimitive("first"), version = 0uL)
                val event = assertIs<DocEvent>(subscription.awaitEvent { it is DocEvent })
                assertEquals("events-doc", event.name)
                assertEquals(1uL, event.version)
                assertNull(event.machine)
            } finally {
                session.close()
            }
        }

    private suspend fun EventSubscription.awaitEvent(
        deadlineMillis: Long = EVENT_READ_DEADLINE_MILLIS,
        matches: (EventNotification) -> Boolean,
    ): EventNotification =
        withTimeout(deadlineMillis) {
            while (true) {
                val notification = receive()
                if (matches(notification)) return@withTimeout notification
            }
            error("unreachable")
        }
}
