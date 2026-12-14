package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.AttachResult
import jp.ydog.herdr.kt.rpc.generated.Display
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.session.ATTACH_READ_DEADLINE_MILLIS
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.PinnedCoreAttach
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.nextEvent
import jp.ydog.herdr.kt.session.readTextUntil
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.TimeSource

private const val ESC = "\u001b"
private const val BEL = "\u0007"
private const val SIZE_DEADLINE_MILLIS: Long = 5_000
private const val INPUT_DEADLINE_MILLIS: Long = 8_000
private const val CORE_WINDOW_BYTES: Int = 256 * 1024
private const val ONE_FRAME_BYTES: Int = 64 * 1024
private const val REPAINT_BOUND_BYTES: Int = 6 * 1024 * 1024

/** The in-band resize report for this 90x20 grid that Core would inject if it produced one. */
private const val CORE_IN_BAND_REPORT = ESC + "[8;20;90t"

/** A viewer's own report, distinct from [CORE_IN_BAND_REPORT], so an injected report cannot pass. */
private const val VIEWER_IN_BAND_REPORT = ESC + "[8;21;90t"
private const val XTGETTCAP_REPLY = ESC + "P1+r544e=787465726d" + ESC + "\\"
private const val WIDE_IN_BAND_REPORT = ESC + "[48;24;80;384;640t"
private const val KITTY_ANSWER = ESC + "_Gi=31;OK" + ESC + "\\"
private const val DA1_ANSWER = ESC + "[?62;22c"
private const val DEFAULT_BACKGROUND_REPLY = ESC + "]11;rgb:2828/2c2c/3434" + BEL
private const val VIEWER_BACKGROUND_REPLY = ESC + "]11;rgb:1111/2222/3333" + BEL

/**
 * TERMINAL-02 against the pinned Core: terminal-generated replies and size control across viewers.
 * Covers the SDK-relevant assertions of the applicable official tests —
 * `crates/herdr-core/tests/m2.rs::size_follows_the_last_active_typing_viewer`,
 * `::an_observer_keeps_the_size_a_terminal_started_with`,
 * `::in_band_resize_reports_belong_to_the_viewer_not_the_core`,
 * `::display_facts_do_not_take_size_leadership_from_an_active_viewer`,
 * `::a_stalled_viewer_blocks_nobody_and_catches_up_with_a_repaint`,
 * `::viewers_learn_when_the_program_ends`,
 * `crates/herdr-core/tests/viewer_activity.rs::automatic_replies_do_not_take_the_size`,
 * `::image_answers_arrive_before_the_replies_after_them`,
 * `::a_viewer_that_shows_no_images_delays_replies_only_briefly`,
 * `crates/herdr-core/src/input.rs::a_different_viewer_cannot_finish_a_reply_string`, and the App
 * v0.1.21 `src/hc.rs::replies_are_tagged_only_on_capable_attach_channels` /
 * `two_app_viewers_answer_queries_without_idle_size_theft` tagging and no-idle-theft rules.
 */
class TerminalViewerControlInteropTest {
    @Test
    fun automaticRepliesReachTheProgramUnchangedAndKeepTheLeaderSize(): Unit =
        runBlocking {
            val core = PinnedCoreFixture.start()
            val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
            var address: String? = null
            try {
                val reply = CORE_IN_BAND_REPORT.encodeToByteArray()
                address = runProgram(session, hexEchoScript(reply.size * 2), 100u, 30u)
                val leader = attachActive(session, address, 100u, 30u)
                assertTrue(leader.automaticInput, "the pinned Core confirms automatic input for this path")
                val leaderStream = assertNotNull(session.stream(leader.channel))
                leaderStream.readTextUntil("|ready|")

                // A second attached viewer types last, so it owns size and display.
                attachActive(session, address, 80u, 24u)
                awaitSize(session, address, 80u, 24u)

                // Duplicated replies are forwarded unchanged: the SDK does not deduplicate them.
                leaderStream.writeAutomaticInput(reply + reply)
                assertEquals(
                    hexOf(reply + reply),
                    leaderStream.readHexUntilDone(),
                    "Core forwards each automatic reply byte unchanged, duplicates included",
                )

                // An automatic reply is not activity: the last typing viewer keeps size and facts.
                assertEquals(80u.toUShort(), TerminalGetRpc.get(session, terminal = address).cols)
                leaderStream.displayFacts(Display(bg = OptionalNullable.Value("#ffffff")))
                awaitSize(session, address, 80u, 24u)

                // Human DATA from the leading viewer does take size ownership.
                leaderStream.write("k".encodeToByteArray())
                awaitSize(session, address, 100u, 30u)
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
                core.close()
            }
        }

    @Test
    fun splitAutomaticRepliesKeepEveryByteAndLeaveTheSize(): Unit =
        runBlocking {
            val core = PinnedCoreFixture.start()
            val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
            var address: String? = null
            try {
                val payload = (XTGETTCAP_REPLY + WIDE_IN_BAND_REPORT).encodeToByteArray()
                address = runProgram(session, hexEchoScript(payload.size), 100u, 30u)
                val idle = attachActive(session, address, 80u, 24u)
                val idleStream = assertNotNull(session.stream(idle.channel))
                idleStream.readTextUntil("|ready|")
                attachActive(session, address, 100u, 30u)
                awaitSize(session, address, 100u, 30u)

                // One frame per byte, the leading ESC alone included. The SDK must not buffer a
                // sequence or wait for its terminator: arbitrary splits are valid input.
                for (byte in payload) idleStream.writeAutomaticInput(byteArrayOf(byte))
                assertEquals(
                    hexOf(payload),
                    idleStream.readHexUntilDone(),
                    "every split byte reached the program once, in order, and no size was taken",
                )
                awaitSize(session, address, 100u, 30u)

                // Typing from the same viewer still takes ownership.
                idleStream.write("k".encodeToByteArray())
                awaitSize(session, address, 80u, 24u)
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
                core.close()
            }
        }

    @Test
    fun anObserverNeverSizesTheTerminalAndAViewerOwnsTheGrid(): Unit =
        runBlocking {
            val core = PinnedCoreFixture.start()
            val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
            var address: String? = null
            try {
                address = runProgram(session, "printf '|ready|'; IFS= read -r l", 73u, 19u)
                val observer = attachObserver(session, address, 40u, 10u)
                val observerStream = assertNotNull(session.stream(observer.channel))
                observerStream.readTextUntil("|ready|")
                awaitSize(session, address, 73u, 19u)

                observerStream.resize(40u.toUShort(), 10u.toUShort())
                awaitSize(session, address, 73u, 19u)
                observerStream.close()
                assertIs<ChannelEvent.Closed>(observerStream.nextEvent())
                awaitSize(session, address, 73u, 19u)

                val viewer = attachActive(session, address, 90u, 20u)
                val viewerStream = assertNotNull(session.stream(viewer.channel))
                viewerStream.readTextUntil("|ready|")
                awaitSize(session, address, 90u, 20u)

                // Zero cells leave the grid alone; the activity it still counts as is covered by
                // aZeroCellResizeTakesActivityWithoutChangingTheGrid.
                viewerStream.resize(0u.toUShort(), 0u.toUShort())
                awaitSize(session, address, 90u, 20u)

                viewerStream.resize(120u.toUShort(), 40u.toUShort())
                awaitSize(session, address, 120u, 40u)
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
                core.close()
            }
        }

    @Test
    fun aZeroCellResizeTakesActivityWithoutChangingTheGrid(): Unit =
        runBlocking {
            val core = PinnedCoreFixture.start()
            val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
            var address: String? = null
            try {
                address = runProgram(session, colorProbeScript(), 100u, 30u)
                val first = attachActive(session, address, 100u, 30u)
                val firstStream = assertNotNull(session.stream(first.channel))
                firstStream.readTextUntil("|ready|")
                attachActive(session, address, 80u, 24u)
                awaitSize(session, address, 80u, 24u)
                // Facts from a viewer that is not the leader are stored, not applied.
                firstStream.displayFacts(Display(bg = OptionalNullable.Value("#112233")))

                // Control: the program still sees the default background.
                firstStream.writeAutomaticInput("a".encodeToByteArray())
                assertEquals(
                    hexOf(DEFAULT_BACKGROUND_REPLY.encodeToByteArray()),
                    firstStream.readHexUntil("|END1", "|first:"),
                    "a viewer that does not lead supplies no display facts",
                )

                // A zero-cell RESIZE is activity: its display facts lead now, the grid does not move.
                firstStream.resize(0u.toUShort(), 0u.toUShort())
                awaitSize(session, address, 80u, 24u)
                firstStream.writeAutomaticInput("b".encodeToByteArray())
                assertEquals(
                    hexOf(VIEWER_BACKGROUND_REPLY.encodeToByteArray()),
                    firstStream.readHexUntil("|END2", "|second:"),
                    "the zero-cell resize made its viewer the display leader",
                )
                awaitSize(session, address, 80u, 24u)
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
                core.close()
            }
        }

    @Test
    fun inBandResizeReportsStayWithTheViewer(): Unit =
        runBlocking {
            val core = PinnedCoreFixture.start()
            val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
            var address: String? = null
            try {
                address = runProgram(session, inBandResizeScript(VIEWER_IN_BAND_REPORT.length), 80u, 24u)
                val viewer = attachActive(session, address, 80u, 24u)
                val stream = assertNotNull(session.stream(viewer.channel))
                stream.readTextUntil("|ready|")

                stream.resize(90u.toUShort(), 20u.toUShort())
                awaitSize(session, address, 90u, 20u)

                // Core changes the grid but injects no report; the viewer produces its own, which
                // differs from the report Core would send for this grid.
                stream.writeAutomaticInput(VIEWER_IN_BAND_REPORT.encodeToByteArray())
                assertEquals(
                    hexOf(VIEWER_IN_BAND_REPORT.encodeToByteArray()),
                    stream.readHexUntilDone(),
                    "exactly the viewer's own report arrived",
                )
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
                core.close()
            }
        }

    @Test
    fun resizeDoesNotInjectAnInBandReport(): Unit =
        runBlocking {
            val core = PinnedCoreFixture.start()
            val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
            var address: String? = null
            try {
                val script =
                    """
                    stty raw -echo min 0 time 2
                    printf '\033[?2048h|ready|'
                    while [ ! -e ${core.scratch}/resized ]; do sleep 0.02; done
                    d=${'$'}(dd bs=256 count=1 2>/dev/null)
                    printf '|got:%s|END' "${'$'}(printf '%s' "${'$'}d" | od -An -tx1 | tr -d ' \n')"
                    sleep 100
                    """.trimIndent()
                address = runProgram(session, script, 80u, 24u)
                val viewer = attachActive(session, address, 80u, 24u)
                val stream = assertNotNull(session.stream(viewer.channel))
                stream.readTextUntil("|ready|")
                stream.resize(90u.toUShort(), 20u.toUShort())
                awaitSize(session, address, 90u, 20u)
                core.touch("resized")
                assertEquals("", stream.readHexUntilDone(), "resize must not inject program input")
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
                core.close()
            }
        }

    @Test
    fun imageAnswersArriveBeforeTheCoreReplyAsAutomaticInputAndAsData(): Unit =
        runBlocking {
            for (automatic in listOf(true, false)) {
                val core = PinnedCoreFixture.start()
                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                val log = ProgramLog.create(core.scratch)
                var address: String? = null
                try {
                    address = runProgram(session, kittyProbeScript(log), 80u, 24u)
                    val viewer = attachActive(session, address, 80u, 24u)
                    val stream = assertNotNull(session.stream(viewer.channel))
                    stream.readTextUntil("|ready|")
                    log.release()
                    stream.readTextUntil("AAAA")
                    val answer = KITTY_ANSWER.encodeToByteArray()
                    if (automatic) stream.writeAutomaticInput(answer) else stream.write(answer)
                    assertEquals(
                        hexOf(answer + DA1_ANSWER.encodeToByteArray()),
                        hexOf(log.awaitInputEndingWith(DA1_ANSWER.encodeToByteArray())),
                        "the program reads the image answer, then Core's DA1, in that order",
                    )
                } finally {
                    address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                    session.close()
                    core.close()
                    log.delete()
                }
            }
        }

    @Test
    fun aViewerThatAnswersNoImageStillLetsTheProgramContinue(): Unit =
        runBlocking {
            val core = PinnedCoreFixture.start()
            val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
            val log = ProgramLog.create(core.scratch)
            var address: String? = null
            try {
                address = runProgram(session, kittyProbeScript(log), 80u, 24u)
                val viewer = attachActive(session, address, 80u, 24u)
                val stream = assertNotNull(session.stream(viewer.channel))
                stream.readTextUntil("|ready|")
                log.release()
                stream.readTextUntil("AAAA")
                assertEquals(
                    hexOf(DA1_ANSWER.encodeToByteArray()),
                    hexOf(log.awaitInputEndingWith(DA1_ANSWER.encodeToByteArray())),
                    "no viewer answer means Core still replies, and no synthetic image answer appears",
                )
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
                core.close()
                log.delete()
            }
        }

    @Test
    fun aStalledViewerBlocksNobodyAndCatchesUpWithARepaint(): Unit =
        runBlocking {
            val core = PinnedCoreFixture.start()
            val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
            var address: String? = null
            try {
                address = runProgram(session, floodScript(), 80u, 24u)
                val stalled = attachActive(session, address, 80u, 24u)
                val stalledStream = assertNotNull(session.stream(stalled.channel))
                val live = attachObserver(session, address, 80u, 24u)
                val liveStream = assertNotNull(session.stream(live.channel))
                liveStream.readTextUntil("|DONE|")

                assertTrue(
                    stalledStream.bufferedByteCount <= CORE_WINDOW_BYTES + ONE_FRAME_BYTES,
                    "a stalled caller buffers no more than Core's window: ${stalledStream.bufferedByteCount}",
                )

                // The stalled stream must not hold up channel 0 on the same connection.
                val started = TimeSource.Monotonic.markNow()
                ServerStatusRpc.status(session)
                assertTrue(started.elapsedNow().inWholeMilliseconds < 1_500, "a stalled stream blocked channel 0")

                val (text, received) = stalledStream.readTextCountingUntil("|DONE|")
                assertTrue(text.contains("|DONE|"), "the stalled viewer caught up")
                assertTrue(
                    received < REPAINT_BOUND_BYTES,
                    "a caught-up viewer gets a repaint instead of the backlog: $received bytes",
                )
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
                core.close()
            }
        }

    @Test
    fun viewersLearnWhenTheProgramEnds(): Unit =
        runBlocking {
            val core = PinnedCoreFixture.start()
            val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
            var address: String? = null
            try {
                address = runProgram(session, "IFS= read -r x; exit 7", 80u, 24u)
                val viewer = attachActive(session, address, 80u, 24u)
                val stream = assertNotNull(session.stream(viewer.channel))
                stream.write("\n".encodeToByteArray())
                val closed = awaitClosed(stream)
                assertEquals("exited", closed.reason?.reason)
                assertEquals(7, closed.reason?.exitCode)

                val plain = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = false)
                try {
                    val plainFailure = assertFailsWith<RpcException> { attachActive(plain, address, 80u, 24u) }
                    assertEquals(
                        "needs_framed",
                        plainFailure.data
                            ?.jsonObject
                            ?.get("kind")
                            ?.jsonPrimitive
                            ?.content,
                    )
                } finally {
                    plain.close()
                }

                val failure = assertFailsWith<RpcException> { attachActive(session, address, 80u, 24u) }
                assertEquals(
                    "finished",
                    failure.data
                        ?.jsonObject
                        ?.get("kind")
                        ?.jsonPrimitive
                        ?.content,
                    "attaching to a finished program is refused, not streamed",
                )
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
                core.close()
            }
        }

    @Test
    fun twoViewersReplyHalvesArriveInOrder(): Unit =
        runBlocking {
            val core = PinnedCoreFixture.start()
            val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
            var address: String? = null
            try {
                val firstHalf = (ESC + "]11;hi").encodeToByteArray()
                val secondHalf = ("there" + ESC + "\\").encodeToByteArray()
                address = runProgram(session, hexEchoScript(firstHalf.size + secondHalf.size), 100u, 30u)
                val first = attachActive(session, address, 100u, 30u)
                val firstStream = assertNotNull(session.stream(first.channel))
                firstStream.readTextUntil("|ready|")
                val second = attachActive(session, address, 80u, 24u)
                val secondStream = assertNotNull(session.stream(second.channel))
                awaitSize(session, address, 80u, 24u)

                // Each viewer answers half of the reply string; neither finishes the other's.
                firstStream.writeAutomaticInput(firstHalf)
                secondStream.writeAutomaticInput(secondHalf)
                assertEquals(hexOf(firstHalf + secondHalf), firstStream.readHexUntilDone())

                // Neither reply counted as typing: the last active viewer keeps the size.
                awaitSize(session, address, 80u, 24u)
            } finally {
                address?.let { terminal -> runCatching { TerminalKillRpc.kill(session, terminal) } }
                session.close()
                core.close()
            }
        }
}

/** A program that reads [bytes] bytes and prints their hex between `|got:` and `|END`. */
private fun hexEchoScript(bytes: Int): String =
    """
    stty raw -echo
    printf '|ready|'
    d=${'$'}(dd bs=1 count=$bytes 2>/dev/null)
    printf '|got:%s|END' "${'$'}(printf '%s' "${'$'}d" | od -An -tx1 | tr -d ' \n')"
    sleep 100
    """.trimIndent()

/** The same program after asking for in-band resize reports (DEC mode 2048). */
private fun inBandResizeScript(bytes: Int): String =
    """
    stty raw -echo
    printf '\033[?2048h'
    printf '|ready|'
    d=${'$'}(dd bs=1 count=$bytes 2>/dev/null)
    printf '|got:%s|END' "${'$'}(printf '%s' "${'$'}d" | od -An -tx1 | tr -d ' \n')"
    sleep 100
    """.trimIndent()

/**
 * A program that answers one background-color query after each of two single-byte triggers, so a
 * display change between the queries is visible.
 */
private fun colorProbeScript(): String =
    """
    stty raw -echo
    printf '|ready|'
    dd bs=1 count=1 of=/dev/null 2>/dev/null
    printf '\033]11;?\007'
    d=${'$'}(dd bs=1 count=${DEFAULT_BACKGROUND_REPLY.length} 2>/dev/null)
    printf '|first:%s|END1' "${'$'}(printf '%s' "${'$'}d" | od -An -tx1 | tr -d ' \n')"
    dd bs=1 count=1 of=/dev/null 2>/dev/null
    printf '\033]11;?\007'
    d=${'$'}(dd bs=1 count=${VIEWER_BACKGROUND_REPLY.length} 2>/dev/null)
    printf '|second:%s|END2' "${'$'}(printf '%s' "${'$'}d" | od -An -tx1 | tr -d ' \n')"
    sleep 100
    """.trimIndent()

/**
 * A program that copies its stdin to [ProgramLog.input] and, after [ProgramLog.release], sends one
 * Kitty image query and waits. The Core answers while the viewer decides whether to reply.
 */
private fun kittyProbeScript(log: ProgramLog): String =
    """
    stty raw -echo
    dd bs=1 of=${log.input} </dev/tty 2>/dev/null &
    printf '|ready|'
    while [ ! -e ${log.go} ]; do sleep 0.02; done
    printf '\033_Gi=31,s=1,v=1,a=q,t=d,f=24;AAAA\033\\\033[c'
    sleep 100
    """.trimIndent()

/** Eight megabytes of output before a marked end, so a viewer that does not read falls far behind. */
private fun floodScript(): String =
    """
    head -c 8000000 /dev/zero | tr '\0' x
    printf '|DONE|'
    sleep 100
    """.trimIndent()

/** A program's input log and the marker file that releases its query, inside the isolated tree. */
private class ProgramLog private constructor(
    private val directory: Path,
) {
    val input: Path = directory.resolve("input")
    val go: Path = directory.resolve("go")

    fun release() {
        Files.writeString(go, "")
    }

    /** The program's stdin so far, once it ends with [marker]; fails after the deadline. */
    suspend fun awaitInputEndingWith(marker: ByteArray): ByteArray {
        val deadline = TimeSource.Monotonic.markNow()
        while (true) {
            val bytes = if (Files.exists(input)) Files.readAllBytes(input) else ByteArray(0)
            if (bytes.endsWith(marker)) return bytes
            if (deadline.elapsedNow().inWholeMilliseconds > INPUT_DEADLINE_MILLIS) {
                fail("program input was '${hexOf(bytes)}', expected to end with '${hexOf(marker)}'")
            }
            delay(20)
        }
    }

    private fun ByteArray.endsWith(marker: ByteArray): Boolean =
        size >= marker.size && marker.indices.all { this[size - marker.size + it] == marker[it] }

    fun delete() {
        directory.toFile().deleteRecursively()
    }

    companion object {
        fun create(root: Path): ProgramLog = ProgramLog(Files.createTempDirectory(root, "terminal-02-"))
    }
}

private suspend fun runProgram(
    session: HerdrSession,
    script: String,
    cols: UInt,
    rows: UInt,
): String = PinnedCoreAttach.run(session, script, cols = cols.toUShort(), rows = rows.toUShort())

private suspend fun attachActive(
    session: HerdrSession,
    terminal: String,
    cols: UInt,
    rows: UInt,
): AttachResult =
    TerminalAttachRpc.attach(
        session,
        cols = cols.toUShort(),
        rows = rows.toUShort(),
        terminal = terminal,
    )

private suspend fun attachObserver(
    session: HerdrSession,
    terminal: String,
    cols: UInt,
    rows: UInt,
): AttachResult =
    TerminalAttachRpc.attach(
        session,
        cols = cols.toUShort(),
        rows = rows.toUShort(),
        terminal = terminal,
        observe = Optional.Value(true),
    )

private suspend fun awaitSize(
    session: HerdrSession,
    terminal: String,
    cols: UInt,
    rows: UInt,
) {
    val expected = cols.toUShort() to rows.toUShort()
    val deadline = TimeSource.Monotonic.markNow()
    while (true) {
        val record = TerminalGetRpc.get(session, terminal = terminal)
        if (record.cols to record.rows == expected) return
        if (deadline.elapsedNow().inWholeMilliseconds > SIZE_DEADLINE_MILLIS) {
            fail("terminal stayed ${record.cols}x${record.rows}, expected ${expected.first}x${expected.second}")
        }
        delay(20)
    }
}

private suspend fun ChannelStream.readHexUntilDone(): String = readHexUntil("|END", "|got:")

private suspend fun ChannelStream.readHexUntil(
    endMarker: String,
    startMarker: String,
): String {
    val text = readTextUntil(endMarker)
    val start = text.lastIndexOf(startMarker)
    val end = text.lastIndexOf(endMarker)
    if (start < 0 || end < start) fail("no hex report for '$startMarker' in '$text'")
    return text.substring(start + startMarker.length, end)
}

private suspend fun ChannelStream.readTextCountingUntil(needle: String): Pair<String, Int> =
    withTimeout(ATTACH_READ_DEADLINE_MILLIS) {
        val text = StringBuilder()
        var received = 0
        while (!text.contains(needle)) {
            when (val event = receive()) {
                is ChannelEvent.Data -> {
                    received += event.bytes.size
                    text.append(event.bytes.decodeToString())
                }

                is ChannelEvent.Resize -> {}

                is ChannelEvent.Closed -> {
                    fail("Core closed the stream before '$needle': ${event.reason?.reason}")
                }
            }
        }
        text.toString() to received
    }

private suspend fun awaitClosed(stream: ChannelStream): ChannelEvent.Closed =
    withTimeout(ATTACH_READ_DEADLINE_MILLIS) {
        var closed: ChannelEvent.Closed? = null
        while (closed == null) {
            when (val event = stream.receive()) {
                is ChannelEvent.Closed -> closed = event
                is ChannelEvent.Data, is ChannelEvent.Resize -> Unit
            }
        }
        checkNotNull(closed)
    }

private fun hexOf(bytes: ByteArray): String =
    bytes.joinToString(separator = "") { byte ->
        (byte.toInt() and 0xff).toString(16).padStart(length = 2, padChar = '0')
    }
