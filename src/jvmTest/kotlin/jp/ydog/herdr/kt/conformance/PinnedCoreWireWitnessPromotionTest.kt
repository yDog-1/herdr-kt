package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.CreatedEvent
import jp.ydog.herdr.kt.events.EventNotification
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.FinishedEvent
import jp.ydog.herdr.kt.events.ForegroundEvent
import jp.ydog.herdr.kt.events.HeartbeatNotification
import jp.ydog.herdr.kt.events.LabelsEvent
import jp.ydog.herdr.kt.events.RemovedEvent
import jp.ydog.herdr.kt.events.TerminalEventNotification
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.PinnedCoreAttach
import jp.ydog.herdr.kt.session.nextEvent
import jp.ydog.herdr.kt.session.readTextUntil
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PinnedCoreWireWitnessPromotionTest {
    @Test
    fun resizesTheGridAndTellsAnOptedInObserverFirst(): Unit =
        runBlocking {
            PinnedCoreFixture.start().use { core ->
                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                var address: String? = null
                try {
                    address = PinnedCoreAttach.run(session, "printf '|ready|'; IFS= read -r line")
                    val viewer =
                        TerminalAttachRpc.attach(
                            session,
                            cols = 80u.toUShort(),
                            rows = 24u.toUShort(),
                            terminal = address,
                            resizeNotifications = Optional.Value(true),
                        )
                    assertFalse(
                        viewer.resizeNotifications,
                        "an active viewer sizes the terminal itself, so Core confirms no grid announcements",
                    )
                    val viewerStream = assertNotNull(session.stream(viewer.channel))
                    viewerStream.readTextUntil("|ready|")
                    val observer =
                        TerminalAttachRpc.attach(
                            session,
                            cols = 80u.toUShort(),
                            rows = 24u.toUShort(),
                            terminal = address,
                            observe = Optional.Value(true),
                            resizeNotifications = Optional.Value(true),
                        )
                    assertTrue(observer.resizeNotifications, "the pinned Core confirms the observer opt-in")
                    val observerStream = assertNotNull(session.stream(observer.channel))
                    val initialGrid = assertIs<ChannelEvent.Resize>(observerStream.nextEvent())
                    assertEquals(80u.toUShort(), initialGrid.cols, "the grid arrives before the first paint")
                    assertEquals(24u.toUShort(), initialGrid.rows)
                    assertIs<ChannelEvent.Data>(observerStream.nextEvent(), "the first paint follows the grid")

                    viewerStream.resize(100u.toUShort(), 40u.toUShort())
                    val resized = TerminalGetRpc.get(session, terminal = address)
                    assertEquals(100u.toUShort(), resized.cols, "a viewer RESIZE changes the terminal's grid")
                    assertEquals(40u.toUShort(), resized.rows)

                    val announcedGrid = assertIs<ChannelEvent.Resize>(observerStream.nextEvent())
                    assertEquals(100u.toUShort(), announcedGrid.cols, "the observer applies the grid first")
                    assertEquals(40u.toUShort(), announcedGrid.rows)
                    assertIs<ChannelEvent.Data>(observerStream.nextEvent(), "the authoritative repaint follows")
                } finally {
                    address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                    session.close()
                }
            }
        }

    @Test
    fun witnessReaderHandlesForegroundWithoutHidingOrderOrBadSequences(): Unit =
        runBlocking {
            val params = JsonObject(emptyMap())
            val foreground = ForegroundEvent(11uL, "t1", null, params)
            val removed = RemovedEvent(12uL, "t1", params)
            val messages = ArrayDeque(listOf(foreground, removed))
            val events = WitnessEvents("t1", 10uL) { messages.removeFirst() }
            assertEquals(removed, events.next())

            val reversed = WitnessEvents("t1", 10uL) { removed }
            assertFailsWith<AssertionError> { assertIs<FinishedEvent>(reversed.next()) }
            val stale = WitnessEvents("t1", 11uL) { foreground }
            assertFailsWith<AssertionError> { stale.next() }
            val staleAfterForeground = ArrayDeque(listOf(foreground, removed.copy(seq = 11uL)))
            val badSequence = WitnessEvents("t1", 10uL) { staleAfterForeground.removeFirst() }
            assertFailsWith<AssertionError> { badSequence.next() }
            val wrongAddress = WitnessEvents("t2", 10uL) { foreground }
            assertFailsWith<AssertionError> { wrongAddress.next() }
            val staleHeartbeat = WitnessEvents("t1", 10uL) { HeartbeatNotification(9uL, params) }
            assertFailsWith<AssertionError> { staleHeartbeat.next() }
        }

    @Test
    fun snapshotThenCreatedLabelsFinishedAndRemovedInOrder(): Unit =
        runBlocking {
            PinnedCoreFixture.start().use { core ->
                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                try {
                    val subscription = Events.subscribe(session)
                    val before = subscription.snapshot.terminals.map { it.address }
                    val address = PinnedCoreAttach.run(session, "IFS= read -r line")
                    assertTrue(address !in before, "the snapshot must predate the terminal this test starts")

                    val events = WitnessEvents(address, subscription.snapshot.seq) { subscription.receive() }
                    val created =
                        assertIs<CreatedEvent>(
                            events.next(),
                        )
                    assertEquals("live", created.record.state)
                    assertEquals(address, created.record.address)

                    TerminalLabelRpc.label(session, labels = mapOf("events" to "on"), terminal = address)
                    val labels =
                        assertIs<LabelsEvent>(
                            events.next(),
                        )
                    assertEquals(address, labels.terminal)
                    assertEquals("on", labels.labels.getValue("events"))

                    TerminalKillRpc.kill(session, terminal = address)
                    val finished =
                        assertIs<FinishedEvent>(
                            events.next(),
                        )
                    assertEquals(address, finished.terminal)
                    assertEquals("killed", finished.reason)
                    assertNull(finished.exitCode)

                    TerminalRmRpc.rm(session, terminal = address)
                    val removed = assertIs<RemovedEvent>(events.next())
                    assertEquals(address, removed.terminal)
                    subscription.close()

                    val sequences = listOf(created.seq, labels.seq, finished.seq, removed.seq)
                    assertEquals(sequences.sorted(), sequences)
                    assertEquals(sequences.size, sequences.toSet().size, "every event has its own sequence")
                    assertTrue(
                        subscription.snapshot.seq <= sequences.first(),
                        "the snapshot sequence is at or below the first delta",
                    )
                } finally {
                    session.close()
                }
            }
        }
}

private class WitnessEvents(
    private val address: String,
    private var sequence: ULong,
    private val receive: suspend () -> EventNotification,
) {
    suspend fun next(): TerminalEventNotification =
        withTimeout(10_000) {
            while (true) {
                val notification = receive()
                if (notification is HeartbeatNotification) {
                    assertTrue(notification.seq >= sequence, "heartbeat sequence must not regress")
                    sequence = notification.seq
                    continue
                }
                val event = assertIs<TerminalEventNotification>(notification)
                assertEquals(address, event.terminal)
                val current = assertNotNull(event.seq)
                assertTrue(current > sequence, "terminal event sequence must increase")
                sequence = current
                if (event !is ForegroundEvent) return@withTimeout event
            }
            error("unreachable")
        }
}
