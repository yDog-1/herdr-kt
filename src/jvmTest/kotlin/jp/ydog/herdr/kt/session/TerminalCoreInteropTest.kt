package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.rpc.generated.Display
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ESCAPE = '\u001b'
private const val BEL = '\u0007'

/**
 * TERMINAL-01 against the pinned Core: attach, raw input and output, resize, focus, display facts,
 * and detach on a live terminal. Pinned wire spec `schema/README.md` at Core v0.1.23.
 */
class TerminalCoreInteropTest {
    @Test
    fun attachesPaintsTypesAndDetachesOnThePinnedCore(): Unit =
        runBlocking {
            val session = PinnedCoreAttach.connect()
            var address: String? = null
            try {
                address =
                    PinnedCoreAttach.run(
                        session,
                        "printf '|ready|'; IFS= read -r line; printf '|got:%s|' \"\$line\"; IFS= read -r line",
                    )
                val attached =
                    TerminalAttachRpc.attach(
                        session,
                        cols = 80u.toUShort(),
                        rows = 24u.toUShort(),
                        terminal = address,
                    )
                assertTrue(attached.automaticInput, "the pinned Core advertises automatic input for this path")
                val stream = assertNotNull(session.stream(attached.channel))
                // The delimited markers come from the program, so the reads cannot pass on an echo.
                stream.readTextUntil("|ready|")
                stream.write("typed\n".encodeToByteArray())
                stream.readTextUntil("|got:typed|")

                stream.close()
                val closed = assertIs<ChannelEvent.Closed>(stream.nextEvent())
                assertNull(closed.reason, "Core answers a viewer detach with an empty close")
                assertEquals(address, TerminalGetRpc.get(session, terminal = address).address)
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
            }
        }

    @Test
    fun resizesTheGridAndTellsAnOptedInObserverFirst(): Unit =
        runBlocking {
            val session = PinnedCoreAttach.connect()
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
                // Read the program's marker before the observer attaches. Output that arrived while no
                // observer watched is then in the paint instead of racing it as live DATA, which made
                // the RESIZE-before-repaint assertion below fail on a slower run.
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

    @Test
    fun focusTakesSizeControlAndReachesTheProgram(): Unit =
        runBlocking {
            val session = PinnedCoreAttach.connect()
            var address: String? = null
            try {
                address =
                    PinnedCoreAttach.run(
                        session,
                        """printf '\033[?1004h'; printf '|ready|'; """ +
                            """IFS= read -r -n 6 reply; printf '|%s|' ${'$'}reply""",
                    )
                val first =
                    TerminalAttachRpc.attach(
                        session,
                        cols = 100u.toUShort(),
                        rows = 40u.toUShort(),
                        terminal = address,
                    )
                val firstStream = assertNotNull(session.stream(first.channel))
                assertEquals(100u.toUShort(), TerminalGetRpc.get(session, terminal = address).cols)

                TerminalAttachRpc.attach(
                    session,
                    cols = 120u.toUShort(),
                    rows = 50u.toUShort(),
                    terminal = address,
                )
                assertEquals(
                    120u.toUShort(),
                    TerminalGetRpc.get(session, terminal = address).cols,
                    "the newest active viewer sizes the terminal",
                )

                firstStream.readTextUntil("|ready|")
                firstStream.focus(gained = true)
                assertEquals(
                    100u.toUShort(),
                    TerminalGetRpc.get(session, terminal = address).cols,
                    "gaining focus makes the older viewer the size owner again",
                )
                firstStream.focus(gained = false)
                assertEquals(
                    100u.toUShort(),
                    TerminalGetRpc.get(session, terminal = address).cols,
                    "losing focus does not hand size control back",
                )
                // The program reads six bytes and prints them, so the closing bar proves it received both reports.
                val report = firstStream.readTextUntil("$ESCAPE[I$ESCAPE[O|")
                assertTrue(report.contains("|$ESCAPE[I$ESCAPE[O|"), "the program received both focus reports")
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
            }
        }

    @Test
    fun displayFactsAnswerTheProgramsDisplayQueries(): Unit =
        runBlocking {
            val session = PinnedCoreAttach.connect()
            var address: String? = null
            try {
                address =
                    PinnedCoreAttach.run(
                        session,
                        """printf '|ready|'; """ +
                            """IFS= read -r -n 1 go; """ +
                            """printf '\033]10;?\007\033]11;?\007\033]12;?\007\033[16t'; """ +
                            """IFS= read -r -n 81 answer; printf '|%s|' ${'$'}answer""",
                    )
                val attached =
                    TerminalAttachRpc.attach(
                        session,
                        cols = 80u.toUShort(),
                        rows = 24u.toUShort(),
                        terminal = address,
                    )
                val stream = assertNotNull(session.stream(attached.channel))
                stream.readTextUntil("|ready|")

                stream.displayFacts(
                    Display(
                        bg = OptionalNullable.Value("#112233"),
                        cell = OptionalNullable.Value(listOf(7u, 14u)),
                        cursor = OptionalNullable.Value("#778899"),
                        fg = OptionalNullable.Value("#445566"),
                    ),
                )
                stream.write("g".encodeToByteArray())

                val answers = stream.readTextUntil("$ESCAPE[6;14;7t|")
                assertTrue(
                    answers.contains("$ESCAPE]10;rgb:4444/5555/6666$BEL"),
                    "FACTS supplies the foreground",
                )
                assertTrue(
                    answers.contains("$ESCAPE]11;rgb:1111/2222/3333$BEL"),
                    "FACTS supplies the background",
                )
                assertTrue(
                    answers.contains("$ESCAPE]12;rgb:7777/8888/9999$BEL"),
                    "FACTS supplies the cursor color",
                )
                // The read needle is the program's own final `|` after the cell answer.
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
            }
        }
}
