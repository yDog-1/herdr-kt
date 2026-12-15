package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.PinnedCoreAttach
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import jp.ydog.herdr.kt.session.nextEvent
import jp.ydog.herdr.kt.session.readTextUntil
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreObserverResizeContractTest {
    @Test
    fun negotiatedObserverReceivesGridBeforeEachPaint(): Unit =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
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

}
