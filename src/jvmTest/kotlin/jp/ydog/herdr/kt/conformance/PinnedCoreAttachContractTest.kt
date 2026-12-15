package jp.ydog.herdr.kt.conformance

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The attach stream half of the pinned wire contract, observed through the isolated fixture.
 *
 * Assertions are taken from the listed class B rows and the frame rows in
 * `docs/inventory/wire-contract.md`. These tests verify the pinned Core's wire behavior only; each
 * row still needs the SDK session and stream layer before it closes. See
 * `docs/inventory/kotlin-b-plan.md` for the uncovered assertions per row.
 */
class PinnedCoreAttachContractTest {
    /** `tests/m0.rs` attach framing and `tests/m2.rs::viewers_learn_when_the_program_ends`, plain half. */
    @Test
    fun plainAttachNeedsFramedMode() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val address = run(conn, 1, """{"argv":["sleep","60"]}""")

            val reply = conn.callJson(2, "terminal.attach", attachParams(address, 80, 24))
            assertEquals(-32000, reply.errorCode())
            assertEquals("needs_framed", reply.errorKind())
        }
    }

    /** `tests/m2.rs::first_paint_then_live_bytes_and_typing`. */
    @Test
    fun attachStreamsFirstPaintThenLiveBytesAndTyping() {
        PinnedCoreFixture.start().use { core ->
            val conn = framedConnection(core)
            val program = "echo first; while read l; do echo got-\$l; done"
            val address = runFramed(conn, 2, """{"argv":["sh","-c","$program"]}""")

            val attach = conn.callFramed(3, "terminal.attach", attachParams(address, 80, 24))
            val result = attach.objectValue("result")!!
            val channel = result.intValue("channel")!!
            assertTrue(channel > 0, "an attach stream gets its own channel: $result")
            assertEquals(true, result["automatic_input"]!!.jsonPrimitive.boolean)
            assertFalse(
                result["resize_notifications"]!!.jsonPrimitive.boolean,
                "an active viewer needs no resize notices",
            )
            val record = result.objectValue("terminal")!!
            assertEquals(address, record.textValue("address"))
            assertEquals(80, record.intValue("cols"))
            assertEquals("live", record.textValue("state"))

            val stream = Stream(conn, channel)
            stream.awaitData("first")
            assertTrue(
                stream.firstData!!.contains("\u001b[!p"),
                "the first frame is the grid paint: ${stream.firstData}",
            )
            assertEquals(PinnedCoreFixture.DATA, stream.kinds.first(), "paint arrives as DATA on the stream channel")

            conn.sendData(channel, "hello\r".toByteArray())
            stream.awaitData("got-hello")
            assertTrue(stream.kinds.all { it == PinnedCoreFixture.DATA }, "stream stays DATA: ${stream.kinds}")
        }
    }

    /** `tests/m2.rs::viewers_learn_when_the_program_ends`, close half. */
    @Test
    fun viewerLearnsWhenTheProgramEnds() {
        PinnedCoreFixture.start().use { core ->
            val conn = framedConnection(core)
            val address = runFramed(conn, 2, """{"argv":["sh","-c","read x; exit 7"]}""")
            val attach = conn.callFramed(3, "terminal.attach", attachParams(address, 80, 24))
            val stream = Stream(conn, attach.objectValue("result")!!.intValue("channel")!!)

            conn.sendData(stream.channel, "\r".toByteArray())
            val close = stream.awaitClose()
            assertTrue(close.payload.isNotEmpty(), "a finished terminal closes with a reason")
            val reason = assertNotNull(stream.closeReason, "CLOSE payload: ${close.payload}")
            assertEquals("exited", reason.textValue("reason"))
            assertEquals(7, reason.intValue("exit_code"))
            assertEquals("null", reason["signal"]!!.jsonPrimitive.content)
            assertTrue(reason.longValue("finished_ms")!! > 0)

            val finished = conn.callFramed(4, "terminal.attach", attachParams(address, 80, 24))
            assertEquals(-32000, finished.errorCode())
            assertEquals("finished", finished.errorKind())
        }
    }

    /** `docs/inventory/wire-contract.md`: viewer CLOSE detaches, core answers an empty CLOSE. */
    @Test
    fun detachAnswersWithAnEmptyClose() {
        PinnedCoreFixture.start().use { core ->
            val conn = framedConnection(core)
            val address = runFramed(conn, 2, """{"argv":["sleep","60"]}""")

            val attach = conn.callFramed(3, "terminal.attach", attachParams(address, 80, 24))
            val channel = attach.objectValue("result")!!.intValue("channel")!!
            assertEquals(80 to 24, sizeOf(getFramed(conn, 4, address)))

            val stream = Stream(conn, channel)
            conn.sendClose(channel)
            val close = stream.awaitClose()
            assertTrue(close.payload.isEmpty(), "a detach answer carries no reason: ${close.payload}")
            assertNull(stream.closeReason)

            val after = getFramed(conn, 5, address)
            assertEquals("live", after.textValue("state"), "a detached viewer leaves the terminal running")
            assertEquals(200, after.intValue("cols"), "no viewer leads the size after a detach")

            val again = conn.callFramed(6, "terminal.attach", attachParams(address, 80, 24))
            assertTrue(again.objectValue("result")!!.intValue("channel")!! > 0)
            assertEquals(80, getFramed(conn, 7, address).intValue("cols"), "the new viewer leads again")
        }
    }

    /** `tests/m2.rs::an_observer_keeps_the_size_a_terminal_started_with`. */
    @Test
    fun observerKeepsTheSizeTheTerminalStartedWith() {
        PinnedCoreFixture.start().use { core ->
            val conn = framedConnection(core)
            val address = runFramed(conn, 2, """{"argv":["sleep","60"],"size":{"cols":73,"rows":19}}""")
            assertEquals(73 to 19, sizeOf(getFramed(conn, 3, address)))

            val watch = ""","observe":true,"resize_notifications":true"""
            val attach = conn.callFramed(4, "terminal.attach", attachParams(address, 40, 10, watch))
            val result = attach.objectValue("result")!!
            assertEquals(true, result["resize_notifications"]!!.jsonPrimitive.boolean)
            assertEquals(73, result.objectValue("terminal")!!.intValue("cols"), "the reply keeps the terminal size")

            val stream = Stream(conn, result.intValue("channel")!!)
            val paint = stream.awaitKind(PinnedCoreFixture.DATA)
            assertEquals(PinnedCoreFixture.RESIZE, stream.kinds.first(), "an observer is told the size first")
            assertEquals(73 to 19, frameSize(stream.frames.first()))
            assertTrue(
                paint.payload.decodeToString().contains("\u001b[!p"),
                "then it gets the grid paint: ${paint.payload.decodeToString()}",
            )
            assertEquals(73 to 19, sizeOf(getFramed(conn, 5, address)), "attaching to watch changes nothing")

            conn.sendClose(stream.channel)
            stream.awaitClose()
            assertEquals(73 to 19, sizeOf(getFramed(conn, 6, address)), "an observer never led the size")
        }

        PinnedCoreFixture.start().use { core ->
            val conn = framedConnection(core)
            val address = runFramed(conn, 2, """{"argv":["sleep","60"],"size":{"cols":73,"rows":19}}""")
            assertEquals(73 to 19, sizeOf(getFramed(conn, 3, address)))

            val attach = conn.callFramed(4, "terminal.attach", attachParams(address, 40, 10, """, "observe":true"""))
            val result = attach.objectValue("result")!!
            assertFalse(result["resize_notifications"]!!.jsonPrimitive.boolean)
            val stream = Stream(conn, result.intValue("channel")!!)
            val paint = stream.awaitKind(PinnedCoreFixture.DATA)
            assertTrue(paint.payload.decodeToString().contains("\u001b[!p"), "the observer receives the grid paint")
            assertEquals(73 to 19, sizeOf(getFramed(conn, 5, address)), "attaching to watch changes nothing")

            conn.sendClose(stream.channel)
            stream.awaitClose()
            assertEquals(73 to 19, sizeOf(getFramed(conn, 6, address)), "an observer never led the size")
        }
    }

    /** `tests/m2.rs::observers_receive_the_terminal_grid_and_a_repaint_when_it_changes`, resize half. */
    @Test
    fun activeViewerTakesSizeAndObserverSeesTheResize() {
        PinnedCoreFixture.start().use { core ->
            val control = core.connect()
            val address = run(control, 1, """{"argv":["sleep","60"],"size":{"cols":73,"rows":19}}""")

            val observerConn = framedConnection(core)
            val attach =
                observerConn.callFramed(
                    2,
                    "terminal.attach",
                    attachParams(address, 40, 10, ""","observe":true,"resize_notifications":true"""),
                )
            val stream = Stream(observerConn, attach.objectValue("result")!!.intValue("channel")!!)
            stream.awaitKind(PinnedCoreFixture.DATA)
            assertEquals(73 to 19, frameSize(stream.frames.first()), "the observer starts from the terminal size")
            var mark = stream.kinds.size

            val activeConn = framedConnection(core)
            val active = activeConn.callFramed(2, "terminal.attach", attachParams(address, 100, 30))
            val activeStream = Stream(activeConn, active.objectValue("result")!!.intValue("channel")!!)
            assertEquals(100 to 30, awaitSize(control, 2, address, 100, 30), "an active viewer leads the size")

            val grown = stream.awaitKind(PinnedCoreFixture.RESIZE)
            assertEquals(100 to 30, frameSize(grown))
            assertTrue(
                stream.kinds.subList(mark, stream.kinds.lastIndex).none { it == PinnedCoreFixture.DATA },
                "the RESIZE precedes the repaint: ${stream.kinds}",
            )
            stream.awaitKind(PinnedCoreFixture.DATA)
            mark = stream.kinds.size

            activeConn.sendResize(activeStream.channel, 120, 40)
            assertEquals(120 to 40, awaitSize(control, 3, address, 120, 40), "a viewer RESIZE reaches the terminal")
            val notice = stream.awaitKind(PinnedCoreFixture.RESIZE)
            assertEquals(120 to 40, frameSize(notice))
            assertTrue(
                stream.kinds.subList(mark, stream.kinds.lastIndex).none { it == PinnedCoreFixture.DATA },
                "the RESIZE precedes the repaint: ${stream.kinds}",
            )
            stream.awaitKind(PinnedCoreFixture.DATA)
            mark = stream.kinds.size

            activeConn.sendClose(activeStream.channel)
            assertTrue(activeStream.awaitClose().payload.isEmpty())
            assertEquals(200 to 120, awaitSize(control, 4, address, 200, 120))
            val headless = stream.awaitKind(PinnedCoreFixture.RESIZE)
            assertEquals(200 to 120, frameSize(headless))
            assertTrue(
                stream.kinds.subList(mark, stream.kinds.lastIndex).none { it == PinnedCoreFixture.DATA },
                "the headless RESIZE precedes the repaint: ${stream.kinds}",
            )
            stream.awaitKind(PinnedCoreFixture.DATA)
            assertEquals("live", get(control, 5, address).textValue("state"))
        }
    }

    /** `tests/m2.rs::legacy_observers_do_not_receive_unsolicited_resize_paints`. */
    @Test
    fun legacyObserversDoNotReceiveUnsolicitedResizePaints() {
        PinnedCoreFixture.start().use { core ->
            val control = core.connect()
            val program = "stty -echo; printf READY; while read x; do printf LIVE; done"
            val address = run(control, 1, """{"argv":["sh","-c","$program"]}""")
            awaitReadText(control, 2, address, "READY")

            val observerConn = framedConnection(core)
            val observerResult =
                observerConn
                    .callFramed(2, "terminal.attach", attachParams(address, 80, 24, ""","observe":true"""))
                    .objectValue("result")!!
            assertFalse(observerResult["resize_notifications"]!!.jsonPrimitive.boolean)
            val observer = Stream(observerConn, observerResult.intValue("channel")!!)
            observer.awaitData("READY")
            observer.awaitQuiet()

            val activeConn = framedConnection(core)
            val active = Stream(activeConn, attachChannel(activeConn, 2, attachParams(address, 60, 20)))
            active.awaitKind(PinnedCoreFixture.DATA)
            assertEquals(60 to 20, awaitSize(control, 3, address, 60, 20))
            assertNull(observer.readWithin(200), "legacy observer received a frame after resize")

            activeConn.sendData(active.channel, "go\r".toByteArray())
            observer.awaitData("LIVE")
        }
    }

    /** `tests/m2.rs::a_stalled_viewer_blocks_nobody_and_catches_up_with_a_repaint`. */
    @Test
    fun stalledViewerStaysWithinItsCreditWindow() {
        PinnedCoreFixture.start().use { core ->
            val control = core.connect()
            // Start the flood after both attaches so DONE cannot arrive in an initial paint.
            val flood =
                "while [ ! -e '${core.scratch}/go' ]; do sleep 0.02; done; " +
                    "head -c 8000000 /dev/zero | tr '\\\\0' x; echo; echo DONE; sleep 60"
            val address = run(control, 1, """{"argv":["sh","-c","$flood"]}""")

            val stalledConn = framedConnection(core)
            val attach = stalledConn.callFramed(2, "terminal.attach", attachParams(address, 80, 24))
            val stalled = Stream(stalledConn, attach.objectValue("result")!!.intValue("channel")!!)
            stalled.credit = false

            val liveConn = framedConnection(core)
            val liveAttach =
                liveConn.callFramed(2, "terminal.attach", attachParams(address, 80, 24, ""","observe":true"""))
            val live = Stream(liveConn, liveAttach.objectValue("result")!!.intValue("channel")!!)

            core.touch("go")
            live.awaitData("DONE", SLOW_MILLIS)
            val drainDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SLOW_MILLIS)
            var quiet = 0
            while (quiet < 3) {
                check(System.nanoTime() < drainDeadline) {
                    "the stalled stream never went quiet: ${stalled.bytes} bytes"
                }
                if (stalled.readWithin(QUIET_MILLIS) == null) quiet++ else quiet = 0
            }
            assertTrue(stalled.bytes > 0, "the stream started")
            assertTrue(stalled.bytes <= WINDOW, "sent ${stalled.bytes} bytes past the $WINDOW credit window")
            assertFalse(stalled.data.contains("DONE"), "the stalled viewer is still behind its credit")

            val started = System.nanoTime()
            val status = stalledConn.callFramed(3, "server.status")
            val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue(status.objectValue("result")!!.intValue("pid")!! > 0, "channel 0 still answers")
            assertTrue(elapsedMillis < 1_000, "a stalled stream never blocks channel 0: $elapsedMillis ms")

            stalledConn.sendCredit(stalled.channel, 64 * 1024 * 1024)
            stalled.awaitData("DONE", SLOW_MILLIS)
            assertTrue(stalled.bytes > WINDOW, "credit restarted the stream")
            assertTrue(
                stalled.bytes < 6 * 1024 * 1024,
                "not the whole 8 MB backlog: ${stalled.bytes} bytes delivered",
            )
        }
    }

    /** `tests/m2.rs::size_follows_the_last_active_typing_viewer`. */
    @Test
    fun focusAndTypingDecideWhichViewerLeads() {
        PinnedCoreFixture.start().use { core ->
            val control = core.connect()
            val address = run(control, 1, """{"argv":["sleep","60"]}""")

            val aConn = framedConnection(core)
            val a = Stream(aConn, attachChannel(aConn, 2, attachParams(address, 100, 30)))
            a.awaitKind(PinnedCoreFixture.DATA)
            assertEquals(100 to 30, awaitSize(control, 2, address, 100, 30), "the first active viewer leads")

            val bConn = framedConnection(core)
            val b = Stream(bConn, attachChannel(bConn, 2, attachParams(address, 80, 24)))
            b.awaitKind(PinnedCoreFixture.DATA)
            assertEquals(80 to 24, awaitSize(control, 3, address, 80, 24), "the newest active viewer leads")

            val watchConn = framedConnection(core)
            val watch =
                Stream(watchConn, attachChannel(watchConn, 2, attachParams(address, 50, 10, ""","observe":true""")))
            watch.awaitKind(PinnedCoreFixture.DATA)
            assertSizeStays(control, 4, address, 80, 24, "an observer never leads the size")
            watchConn.sendClose(watch.channel)
            watch.awaitClose()

            aConn.sendFocus(a.channel, true)
            assertEquals(100 to 30, awaitSize(control, 5, address, 100, 30), "focus returns leadership")

            bConn.sendData(b.channel, "x".toByteArray())
            assertEquals(80 to 24, awaitSize(control, 6, address, 80, 24), "typing returns leadership")

            bConn.sendClose(b.channel)
            b.awaitClose()
            assertEquals(100 to 30, awaitSize(control, 7, address, 100, 30), "a is the last active viewer")

            aConn.sendClose(a.channel)
            a.awaitClose()
            assertEquals(200 to 120, awaitSize(control, 8, address, 200, 120), "no viewer leaves the headless size")
        }
    }

    /** `tests/m2.rs::display_changes_notify_an_idle_subscribed_program`, light and dark notifications. */
    @Test
    fun displayChangesNotifyIdleSubscribedProgram() {
        PinnedCoreFixture.start().use { core ->
            val control = core.connect()
            val program =
                "echo START; while [ ! -e '${core.scratch}/go' ]; do sleep 0.02; done; stty raw -echo; " +
                    "printf '\\033[?2031h'; echo READY; cat > '${core.scratch}/replies'"
            val params = """{"argv":["sh","-c",${kotlinx.serialization.json.JsonPrimitive(program)}]}"""
            val address = run(control, 1, params)
            awaitReadText(control, 2, address, "START")
            val conn = framedConnection(core)
            val stream =
                Stream(conn, attachChannel(conn, 2, attachParams(address, 80, 24, ""","display":{"bg":"#000000"}""")))
            stream.awaitKind(PinnedCoreFixture.DATA)
            core.touch("go")
            stream.awaitData("READY")
            val replies = core.scratch.resolve("replies")

            fun awaitReplies(expected: ByteArray) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (System.nanoTime() < deadline) {
                    if (Files.exists(replies) && Files.readAllBytes(replies).contentEquals(expected)) return
                    Thread.sleep(20)
                }
                val actual = if (Files.exists(replies)) Files.readAllBytes(replies).toList() else emptyList()
                assertEquals(expected.toList(), actual)
            }
            conn.sendFacts(stream.channel, """{"bg":"#ffffff"}""")
            awaitReplies("\u001b[?997;2n".toByteArray())
            conn.sendFacts(stream.channel, """{"bg":"#000000"}""")
            awaitReplies("\u001b[?997;2n\u001b[?997;1n".toByteArray())
        }
    }

    /** `tests/m2.rs::display_facts_do_not_take_size_leadership_from_an_active_viewer`. */
    @Test
    fun displayFactsNeverTakeSizeLeadership() {
        PinnedCoreFixture.start().use { core ->
            val control = core.connect()
            val address = run(control, 1, """{"argv":["sleep","60"]}""")

            val aConn = framedConnection(core)
            val a = Stream(aConn, attachChannel(aConn, 2, attachParams(address, 100, 30)))
            a.awaitKind(PinnedCoreFixture.DATA)
            val bConn = framedConnection(core)
            val b = Stream(bConn, attachChannel(bConn, 2, attachParams(address, 80, 24)))
            b.awaitKind(PinnedCoreFixture.DATA)
            aConn.sendFocus(a.channel, true)
            assertEquals(100 to 30, awaitSize(control, 2, address, 100, 30), "a leads after focus")
            bConn.sendData(b.channel, "typing".toByteArray())
            assertEquals(80 to 24, awaitSize(control, 2, address, 80, 24), "b leads after typing")

            aConn.sendFacts(a.channel, """{"bg":"#ffffff"}""")
            val record = aConn.callFramed(3, "terminal.get", terminalParams(address)).objectValue("result")!!
            assertEquals(80 to 24, record.intValue("cols") to record.intValue("rows"), "facts sender sees b's grid")
            assertSizeStays(control, 3, address, 80, 24, "display facts never take leadership")

            aConn.sendFacts(a.channel, """{"fg":"#010203","bg":"#000000","cell":[9,18]}""")
            assertSizeStays(control, 4, address, 80, 24, "a cell fact never takes leadership")

            aConn.sendFocus(a.channel, true)
            assertEquals(
                100 to 30,
                awaitSize(control, 5, address, 100, 30),
                "the same stream's FOCUS does lead, so the open stream is not why facts were ignored",
            )

            val echoConn = framedConnection(core)
            val echoAddress = runFramed(echoConn, 2, """{"argv":["cat"]}""")
            val echo = Stream(echoConn, attachChannel(echoConn, 2, attachParams(echoAddress, 80, 24)))
            echo.awaitKind(PinnedCoreFixture.DATA)
            echoConn.sendFacts(echo.channel, """{"bg":"#ffffff"}""" + '\n')
            assertNoText(control, 3, echoAddress, "bg", "a FACTS payload never reaches the program as input")
            echoConn.sendData(echo.channel, ("""{"bg":"#ffffff"}""" + '\r').toByteArray())
            awaitReadText(control, 4, echoAddress, "bg")
        }
    }

    /** `tests/m2.rs::first_paint_then_live_bytes_and_typing`, the `resumed` viewer case. */
    @Test
    fun resumedViewerRejoinsWithoutSizeLeadership() {
        PinnedCoreFixture.start().use { core ->
            val control = core.connect()
            val address = run(control, 1, """{"argv":["sleep","60"]}""")

            val aConn = framedConnection(core)
            val a = Stream(aConn, attachChannel(aConn, 2, attachParams(address, 100, 30)))
            a.awaitKind(PinnedCoreFixture.DATA)
            assertEquals(100 to 30, awaitSize(control, 2, address, 100, 30), "the active viewer leads")

            val resumedConn = framedConnection(core)
            val resumed =
                Stream(resumedConn, attachChannel(resumedConn, 2, attachParams(address, 70, 20, ""","resumed":true""")))
            val paint = resumed.awaitKind(PinnedCoreFixture.DATA)
            assertTrue(paint.payload.isNotEmpty(), "a resumed viewer still gets a first paint")
            assertEquals(100 to 30, awaitSize(control, 3, address, 100, 30), "a resumed viewer never leads")

            val cConn = framedConnection(core)
            val c = Stream(cConn, attachChannel(cConn, 2, attachParams(address, 70, 20)))
            c.awaitKind(PinnedCoreFixture.DATA)
            assertEquals(70 to 20, awaitSize(control, 4, address, 70, 20), "without resumed the viewer leads")
        }
    }

    /** `tests/m2.rs::first_paint_then_live_bytes_and_typing`, the `history` scrollback case. */
    @Test
    fun historyPrependsScrollbackToTheFirstPaint() {
        PinnedCoreFixture.start().use { core ->
            val control = core.connect()
            val program = "i=0; while [ \$i -lt 300 ]; do i=\$((i+1)); echo line-\$i; done; sleep 60"
            val address = run(control, 1, """{"argv":["sh","-c","$program"]}""")
            awaitReadText(control, 2, address, "line-300")

            val plain = paintLineNumbers(core, address, "")
            val withHistory = paintLineNumbers(core, address, ""","history":8""")
            assertEquals(
                plain.first() - 8,
                withHistory.first(),
                "history replays the eight lines before the paint: $plain vs $withHistory",
            )
            assertEquals(
                plain.size + 8,
                withHistory.size,
                "history adds exactly eight lines: $plain vs $withHistory",
            )
            assertEquals(
                (plain.first() - 8 until plain.first()).toSet(),
                withHistory - plain,
                "the second paint adds only the older lines",
            )
            assertEquals(emptySet(), plain - withHistory, "history only prepends lines")
            assertFalse(1 in plain, "a paint without history stops above line 1: $plain")
            assertTrue(1 in paintLineNumbers(core, address, ""","history":300"""), "history=300 reaches line 1")
        }
    }

    /** `tests/m2.rs::viewers_learn_when_the_program_ends`, the `killed` case. */
    @Test
    fun killedProgramClosesWithItsSignal() {
        PinnedCoreFixture.start().use { core ->
            val conn = framedConnection(core)
            val address = runFramed(conn, 2, """{"argv":["sleep","60"]}""")
            val attach = conn.callFramed(3, "terminal.attach", attachParams(address, 80, 24))
            val stream = Stream(conn, attach.objectValue("result")!!.intValue("channel")!!)
            stream.awaitKind(PinnedCoreFixture.DATA)

            val killed = conn.callFramed(4, "terminal.kill", terminalParams(address)).objectValue("result")!!
            assertEquals("finished", killed.textValue("state"))
            assertEquals("killed", killed.textValue("reason"))
            assertEquals(1, killed.intValue("signal"), "a polite kill hangs up first: $killed")
            assertEquals("null", killed["exit_code"]!!.jsonPrimitive.content, "a signalled exit has no code")

            val close = stream.awaitClose()
            val reason = assertNotNull(stream.closeReason, "CLOSE payload: ${close.payload}")
            assertEquals("killed", reason.textValue("reason"))
            assertEquals("null", reason["exit_code"]!!.jsonPrimitive.content)
            assertEquals(1, reason.intValue("signal"))
            assertTrue(reason.longValue("finished_ms")!! > 0)
        }
    }

    /** `tests/m2.rs::viewers_learn_when_the_program_ends`, the `server_stop` case. */
    @Test
    fun serverStopClosesViewersWithServerStop() {
        PinnedCoreFixture.start().use { core ->
            val conn = framedConnection(core)
            val address = runFramed(conn, 2, """{"argv":["sleep","60"]}""")
            val attach = conn.callFramed(3, "terminal.attach", attachParams(address, 80, 24))
            val stream = Stream(conn, attach.objectValue("result")!!.intValue("channel")!!)
            stream.awaitKind(PinnedCoreFixture.DATA)

            core.stopServer()

            val close = stream.awaitClose()
            val reason = assertNotNull(stream.closeReason, "CLOSE payload: ${close.payload}")
            assertEquals("server_stop", reason.textValue("reason"))
            assertEquals("null", reason["exit_code"]!!.jsonPrimitive.content)
            assertTrue(reason.longValue("finished_ms")!! > 0)
            core.stopServer()
        }
    }

    /** `tests/m1.rs::spawn_failure_is_reported_and_leaves_nothing_running`. */
    @Test
    fun spawnFailureLeavesNoTerminalBehind() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val before = conn.callJson(1, "terminal.list", """{"all":true}""").objectValue("result")!!
            val beforeCount = before.arrayValue("terminals")!!.size

            val failed = conn.callJson(2, "terminal.run", """{"argv":["/no/such/program"]}""")
            assertEquals(-32000, failed.errorCode())
            assertEquals("spawn_failed", failed.errorKind())

            val after = conn.callJson(3, "terminal.list", """{"all":true}""").objectValue("result")!!
            val terminals = after.arrayValue("terminals")!!.map { it.jsonObject }
            assertEquals(beforeCount, terminals.size, "a failed spawn leaves no terminal: $after")
            assertTrue(
                terminals.none { argvOf(it).contains("/no/such/program") },
                "no record names the failed program: $after",
            )
        }
    }

    /** A reading view over one attach channel: DATA, RESIZE, and CLOSE, with the bytes it saw. */
    private class Stream(
        private val conn: PinnedCoreFixture.Connection,
        val channel: Int,
    ) {
        val data = StringBuilder()
        val frames = mutableListOf<PinnedCoreFixture.Frame>()
        var bytes = 0
        var credit = true
        var firstData: String? = null
        var closePayload: ByteArray? = null
        var closeReason: JsonObject? = null

        val kinds: List<Int> get() = frames.map { it.kind }

        /** Reads the next frame on this channel, keeping frames of other channels stashed. */
        fun readWithin(millis: Long) = conn.readFrameWhere(millis) { it.channel == channel }?.also { record(it) }

        fun awaitData(
            needle: String,
            millis: Long = DEFAULT_MILLIS,
        ) {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
            while (!data.contains(needle)) {
                val left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                check(left > 0) { "no '$needle' in $bytes bytes on channel $channel: $data" }
                readWithin(left)
            }
        }

        fun awaitKind(
            kind: Int,
            millis: Long = DEFAULT_MILLIS,
        ): PinnedCoreFixture.Frame {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
            while (true) {
                val left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                check(left > 0) { "no kind $kind on channel $channel within $millis ms; saw $kinds" }
                val frame = readWithin(left) ?: continue
                if (frame.kind == kind) return frame
            }
        }

        fun awaitClose(millis: Long = DEFAULT_MILLIS) = awaitKind(PinnedCoreFixture.CLOSE, millis)

        fun awaitQuiet(millis: Long = SLOW_MILLIS) {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
            while (true) {
                check(System.nanoTime() < deadline) { "channel $channel never went quiet after $bytes bytes" }
                if (readWithin(QUIET_MILLIS) == null) return
            }
        }

        private fun record(frame: PinnedCoreFixture.Frame) {
            if (frame.channel != channel) return
            frames += frame
            when (frame.kind) {
                PinnedCoreFixture.DATA -> {
                    bytes += frame.payload.size
                    val text = frame.payload.decodeToString()
                    if (firstData == null) firstData = text
                    data.append(text)
                    if (credit) conn.sendCredit(channel, frame.payload.size)
                }

                PinnedCoreFixture.CLOSE -> {
                    closePayload = frame.payload
                    if (frame.payload.isNotEmpty()) {
                        closeReason = Json.parseToJsonElement(frame.payload.decodeToString()).jsonObject
                    }
                }
            }
        }
    }

    private fun framedConnection(core: PinnedCoreFixture): PinnedCoreFixture.Connection =
        core.connect().also { it.callJson(1, "hello", """{"framed":true}""") }

    private fun attachChannel(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        params: String,
    ): Int = conn.callFramed(id, "terminal.attach", params).objectValue("result")!!.intValue("channel")!!

    private fun assertSizeStays(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        address: String,
        cols: Int,
        rows: Int,
        why: String,
        millis: Long = SETTLE_MILLIS,
    ) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
        var reads = 0
        while (true) {
            val record = get(conn, id, address)
            assertEquals(cols to rows, sizeOf(record), "$why: $record")
            assertEquals("live", record.textValue("state"), "$why: $record")
            reads++
            if (System.nanoTime() >= deadline) break
            Thread.sleep(POLL_MILLIS)
        }
        assertTrue(reads > 1, "$why: read only $reads times in $millis ms")
    }

    private fun assertNoText(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        address: String,
        needle: String,
        why: String,
        millis: Long = SETTLE_MILLIS,
    ) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
        do {
            val text =
                conn.callJson(id, "terminal.read", terminalParams(address)).objectValue("result")!!.textValue("text")!!
            assertFalse(text.contains(needle), "$why: $text")
            Thread.sleep(POLL_MILLIS)
        } while (System.nanoTime() < deadline)
    }

    private fun paintLineNumbers(
        core: PinnedCoreFixture,
        address: String,
        extra: String,
    ): Set<Int> {
        val conn = framedConnection(core)
        val stream = Stream(conn, attachChannel(conn, 2, attachParams(address, 80, 24, ""","observe":true$extra""")))
        stream.awaitKind(PinnedCoreFixture.DATA)
        stream.awaitQuiet()
        conn.sendClose(stream.channel)
        stream.awaitClose()
        return LINE_NUMBER.findAll(stream.data).map { it.groupValues[1].toInt() }.toSortedSet()
    }

    private fun argvOf(record: JsonObject): List<String> {
        val argv = record.arrayValue("argv") ?: return emptyList()
        return argv.map { it.jsonPrimitive.content }
    }

    private fun run(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        params: String,
    ): String = conn.callJson(id, "terminal.run", params).objectValue("result")!!.textValue("address")!!

    private fun runFramed(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        params: String,
    ): String = conn.callFramed(id, "terminal.run", params).objectValue("result")!!.textValue("address")!!

    private fun get(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        address: String,
    ): JsonObject = conn.callJson(id, "terminal.get", terminalParams(address)).objectValue("result")!!

    private fun getFramed(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        address: String,
    ): JsonObject = conn.callFramed(id, "terminal.get", terminalParams(address)).objectValue("result")!!

    private fun awaitSize(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        address: String,
        cols: Int,
        rows: Int,
        millis: Long = DEFAULT_MILLIS,
    ): Pair<Int, Int> {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
        var last: Pair<Int, Int>? = null
        while (System.nanoTime() < deadline) {
            last = sizeOf(get(conn, id, address))
            if (last == cols to rows) return last
            Thread.sleep(50)
        }
        throw AssertionError("$address stayed $last, wanted ${cols to rows}")
    }

    private fun terminalParams(address: String): String = """{"terminal":"$address"}"""

    private fun attachParams(
        address: String,
        cols: Int,
        rows: Int,
        extra: String = "",
    ): String = """{"terminal":"$address","cols":$cols,"rows":$rows$extra}"""

    private fun sizeOf(record: JsonObject): Pair<Int, Int> = record.intValue("cols")!! to record.intValue("rows")!!

    private fun frameSize(frame: PinnedCoreFixture.Frame): Pair<Int, Int> {
        val payload = ByteBuffer.wrap(frame.payload).order(ByteOrder.LITTLE_ENDIAN)
        return payload.short.toInt() to payload.short.toInt()
    }

    private companion object {
        /** Core's per-stream starting credit, `wire::WINDOW`. */
        const val WINDOW = 256 * 1024
        const val DEFAULT_MILLIS = 5_000L
        const val SLOW_MILLIS = 15_000L
        const val QUIET_MILLIS = 400L
        const val POLL_MILLIS = 100L
        const val SETTLE_MILLIS = 300L
        val LINE_NUMBER = Regex("""line-(\d+)""")
    }
}
