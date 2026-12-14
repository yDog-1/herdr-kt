package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.EventSubscription
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.FinishedEvent
import jp.ydog.herdr.kt.events.ForegroundEvent
import jp.ydog.herdr.kt.events.KeepEvent
import jp.ydog.herdr.kt.events.LabelsEvent
import jp.ydog.herdr.kt.events.LostEvent
import jp.ydog.herdr.kt.events.MissedNotification
import jp.ydog.herdr.kt.events.RemovedEvent
import jp.ydog.herdr.kt.events.RestartedEvent
import jp.ydog.herdr.kt.events.SizeEvent
import jp.ydog.herdr.kt.events.StatusEvent
import jp.ydog.herdr.kt.events.TerminalEventNotification
import jp.ydog.herdr.kt.events.TitleEvent
import jp.ydog.herdr.kt.events.TurnEvent
import jp.ydog.herdr.kt.rpc.generated.Display
import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.RunResult
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeepRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.ScriptedTransport
import jp.ydog.herdr.kt.session.SessionException
import jp.ydog.herdr.kt.session.SessionLimits
import jp.ydog.herdr.kt.session.helloResult
import jp.ydog.herdr.kt.session.methodName
import jp.ydog.herdr.kt.session.plainResult
import jp.ydog.herdr.kt.session.requestId
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val WINDOW = 256 * 1024
private const val MIB = 1024 * 1024
private const val WAIT = 15_000L
private const val READY = "|ready|"
private const val DONE = "|done|"
private const val GATED_OUTPUT = "stty -echo; printf '$READY'; read -r go; printf '$DONE'; read -r end"

class PinnedCoreWireObligationProofTest {
    @Test
    fun framedEventsExposeProgramFactsAndEndPayloads() =
        withWireCore(mapOf("HC_FOREGROUND_MS" to "30")) {
            withWireSession { session, _ ->
                val events = Events.subscribe(session)
                val program =
                    program(
                        session,
                        "stty -echo; read -r go; ${status("state=working:app=proof:progress=40")}; " +
                            "${status("id=child:state=idle")}; ${status("state=done:msg=QWxsIGRvbmU=")}; " +
                            "printf '\\033]0;proof title\\007'; read -r go; exit 23",
                    )
                val foreground = assertNotNull(events.next<ForegroundEvent>(program.address).foreground)
                assertEquals(program.pid, OptionalNullable.Value(foreground.pid.toUInt()))
                assertEquals("sh", foreground.name)
                assertEquals(listOf("sh", "-c"), foreground.argv.take(2))
                assertEquals(TerminalGetRpc.get(session, program.address).cwd, foreground.cwd)
                val stream = attach(session, program.address, cols = 93u, rows = 28u)
                val size = events.next<SizeEvent>(program.address)
                assertEquals(93u.toUShort(), size.cols)
                assertEquals(28u.toUShort(), size.rows)

                stream.write("go\n".encodeToByteArray())
                val working = events.next<StatusEvent>(program.address)
                val status = assertNotNull(working.status)
                assertEquals("working", status.state)
                assertEquals(Optional.Value("proof"), status.app)
                assertEquals(OptionalNullable.Value(40u.toUByte()), status.progress)
                assertTrue(working.reported)
                assertTrue(assertNotNull(working.statusMs) > 0uL)
                val child = events.next<StatusEvent>(program.address)
                assertEquals("idle", child.records.getValue("child").state)
                assertEquals(status, child.status)
                assertEquals(working.statusMs, child.statusMs)
                val done = events.next<StatusEvent>(program.address)
                assertEquals("done", done.status?.state)
                assertEquals(Optional.Value("All done"), done.status?.msg)
                assertEquals(child.records, done.records)
                val turn = events.next<TurnEvent>(program.address)
                assertEquals(1uL, turn.turn)
                assertEquals("done", turn.state)
                assertTrue(turn.seq > done.seq)
                assertEquals("proof title", events.next<TitleEvent>(program.address).title)

                stream.write("end\n".encodeToByteArray())
                val clear = events.next<StatusEvent>(program.address)
                assertNull(clear.status)
                assertTrue(clear.records.isEmpty())
                assertTrue(clear.reported)
                val finished = events.next<FinishedEvent>(program.address)
                assertTrue(finished.seq > clear.seq)
                assertEquals("exited", finished.reason)
                assertEquals(23, finished.exitCode)
                assertNull(finished.signal)
                assertTrue(assertNotNull(finished.finishedMs) > 0uL)
            }
        }

    @Test
    fun labelsEventCarriesARecordOnlyWhenTheTerminalEntersTheFilter() =
        withWireCore {
            withWireSession { session, _ ->
                val address = program(session, "exec sleep 100").address
                val selection = Events.subscribe(session, labels = mapOf("team" to "wire"))
                assertTrue(selection.snapshot.terminals.isEmpty())
                val labeled = TerminalLabelRpc.label(session, mapOf("team" to "wire"), address)
                val entered = selection.next<LabelsEvent>(address)
                assertEquals(labeled, entered.record)
                assertEquals(mapOf("team" to "wire"), entered.labels)
                TerminalLabelRpc.label(session, mapOf("team" to ""), address)
                val left = selection.next<LabelsEvent>(address)
                assertTrue(left.seq > entered.seq)
                assertTrue(left.labels.isEmpty())
                assertNull(left.record)
            }
        }

    @Test
    fun keptProgramEventsDistinguishLossFromReplacement() =
        withWireCore(mapOf("SHELL" to "/bin/sh")) {
            withWireSession { session, _ ->
                val program = program(session, "stty -echo; printf '$READY'; read -r go; kill -TERM \$\$")
                val address = program.address
                val events = Events.subscribe(session, terminal = address)
                val stream = attach(session, address)
                stream.readThrough(READY)
                TerminalKeepRpc.keep(session, keep = true, terminal = address)
                val keep = events.next<KeepEvent>(address)
                assertTrue(keep.keep)
                stream.write("go\n".encodeToByteArray())
                val lost = events.next<LostEvent>(address)
                assertTrue(lost.seq > keep.seq)
                assertEquals("signaled", lost.reason)
                assertEquals(15, lost.signal)
                assertNull(lost.exitCode)
                assertNull(lost.finishedMs)
                val reason = assertNotNull(stream.closeEvent().reason)
                assertEquals(lost.reason, reason.reason)
                assertEquals(lost.signal, reason.signal)
                assertNull(reason.exitCode)
                assertNull(reason.finishedMs)

                val restarted = events.next<RestartedEvent>(address)
                assertTrue(restarted.seq > lost.seq)
                assertEquals(address, restarted.record.address)
                assertEquals("live", restarted.record.state)
                assertEquals(Optional.Value(true), restarted.record.keep)
                assertEquals(OptionalNullable.Null, restarted.record.reason)
                assertNotEquals(program.pid, restarted.record.pid)
                assertEquals(TerminalGetRpc.get(session, address).pid, restarted.record.pid)
                val replacement = attach(session, address)
                assertNotEquals(stream.channel, replacement.channel)
                replacement.write("printf '|new-%s|' shell\n".encodeToByteArray())
                replacement.readThrough("|new-shell|")
            }
        }

    @Test
    fun realRelayDowngradeClosesTheOldStreamAndRenegotiatesDataFallback() =
        withDowngradeRoute { session, wire, downgraded ->
            val address =
                program(
                    session,
                    "stty raw -echo; printf '$READY'; while true; do od -An -tx1 -N3; done",
                    on = OptionalNullable.Value("peer"),
                ).address
            val capable = TerminalAttachRpc.attach(session, 80u, 24u, address)
            assertTrue(capable.automaticInput)
            val original = assertNotNull(session.stream(capable.channel))
            original.readThrough(READY)
            val input = byteArrayOf(0x00, 0xff.toByte(), 0x41)
            original.writeAutomaticInput(input)
            wire.assertSingleInput(capable.channel, kind = 6, input)
            original.readThrough("00 ff 41")
            val gridObserver = attach(session, address, confirmedObserver = true)
            gridObserver.assertResize(80u, 24u)
            assertIs<ChannelEvent.Data>(gridObserver.receive())

            Files.createFile(downgraded)
            assertNull(original.closeEvent().reason, "the relay must end the formerly capable input stream")
            assertNull(gridObserver.closeEvent().reason, "the relay must end the formerly capable grid stream")
            assertFailsWith<SessionException> { original.writeAutomaticInput(input) }
            val unconfirmed = TerminalAttachRpc.attach(session, 80u, 24u, address)
            assertFalse(unconfirmed.automaticInput)
            assertNotEquals(capable.channel, unconfirmed.channel)
            val fallback = assertNotNull(session.stream(unconfirmed.channel))
            val legacyInput = byteArrayOf(0x42, 0x00, 0xfd.toByte())
            fallback.writeAutomaticInput(legacyInput)
            wire.assertSingleInput(unconfirmed.channel, kind = 0, legacyInput)
            fallback.readThrough("42 00 fd")

            val legacyObserver =
                TerminalAttachRpc.attach(
                    session,
                    80u,
                    24u,
                    address,
                    observe = Optional.Value(true),
                    resizeNotifications = Optional.Value(true),
                )
            assertFalse(legacyObserver.resizeNotifications, "the relay cannot confirm the observer's opt-in")
            val observer = assertNotNull(session.stream(legacyObserver.channel))
            observer.readThrough("42 00 fd")
            val events = Events.subscribe(session, terminal = address)
            fallback.resize(99u, 31u)
            val size = events.next<SizeEvent>(address)
            assertEquals(99u.toUShort(), size.cols)
            assertEquals(31u.toUShort(), size.rows)
            fallback.write(byteArrayOf(0x50, 0x51, 0x52))
            val liveData = observer.readThrough("50 51 52")
            assertFalse(0x18.toByte() in liveData, "no replacement paint on the legacy route")
        }

    @Test
    fun unconfirmedObserverTracksGridThroughEventsAndStillGetsLiveData() =
        withWireCore {
            withWireSession { session, _ ->
                val address = program(session, GATED_OUTPUT).address
                val viewer = attach(session, address)
                viewer.readThrough(READY)
                val events = Events.subscribe(session, terminal = address)
                val legacy = TerminalAttachRpc.attach(session, 80u, 24u, address, observe = Optional.Value(true))
                assertFalse(legacy.resizeNotifications)
                val observer = assertNotNull(session.stream(legacy.channel))
                observer.readThrough(READY)
                val confirmed =
                    TerminalAttachRpc.attach(
                        session,
                        80u,
                        24u,
                        address,
                        observe = Optional.Value(true),
                        resizeNotifications = Optional.Value(true),
                    )
                assertTrue(confirmed.resizeNotifications)
                val control = assertNotNull(session.stream(confirmed.channel))
                control.assertResize(80u, 24u)
                assertIs<ChannelEvent.Data>(control.receive())

                observer.resize(65u, 17u)
                viewer.resize(0u, 19u)
                viewer.resize(84u, 0u)
                viewer.resize(101u, 36u)
                val size = events.next<SizeEvent>(address)
                assertEquals(101u.toUShort(), size.cols, "the observer's client-to-Core RESIZE cannot change the grid")
                assertEquals(36u.toUShort(), size.rows)
                control.assertResize(101u, 36u)
                assertEquals(0x18.toByte(), assertIs<ChannelEvent.Data>(control.receive()).bytes.first())
                viewer.write("go\n".encodeToByteArray())
                val afterResize = observer.readThrough(DONE)
                assertFalse(0x18.toByte() in afterResize, "unconfirmed observer must not receive a replacement paint")
            }
        }

    @Test
    fun stalledViewerSkipsBacklogAndOnlyTheLatestGridPrecedesItsRepaint() =
        withWireCore {
            withWireSession { session, wire ->
                val floodBytes = 8 * MIB
                val script =
                    "stty -echo; printf '$READY'; read -r go; " +
                        "head -c $floodBytes /dev/zero | tr '\\0' x; printf '$DONE'; read -r end"
                val address = program(session, script).address
                val stalled = attach(session, address)
                val active = attach(session, address)
                val resizes = attach(session, address, confirmedObserver = true)
                val factEvents = Events.subscribe(session, terminal = address)
                active.readThrough(READY)
                active.write("go\n".encodeToByteArray())
                val live = active.readThrough(DONE, limit = floodBytes + WINDOW)
                assertEquals(floodBytes, live.count { it == 'x'.code.toByte() }, "live viewer receives the full flood")
                stalled.awaitInitialWindow()
                resizes.awaitInitialWindow()
                assertEquals(0L, wire.credits(stalled.channel))
                assertEquals(0L, wire.credits(resizes.channel))
                assertTrue(ServerStatusRpc.status(session).pid > 0u)
                val otherAddress = program(session, GATED_OUTPUT).address
                val other = attach(session, otherAddress)
                other.readThrough(READY)
                other.write("go\n".encodeToByteArray())
                other.readThrough(DONE)
                assertEquals(0L, wire.credits(stalled.channel))
                assertEquals(0L, wire.credits(resizes.channel))
                val recovered = stalled.readThrough(DONE, limit = 4 * MIB + WINDOW)
                assertTrue(0x18.toByte() in recovered.drop(1), "overflow must supply a second CAN-led paint")
                assertTrue(recovered.size < floodBytes)
                assertEquals(recovered.size.toLong(), wire.credits(stalled.channel))

                for ((cols, rows) in listOf(85 to 25, 91 to 29, 103 to 33)) {
                    active.resize(cols.toUShort(), rows.toUShort())
                    val applied = factEvents.next<SizeEvent>(address)
                    assertEquals(cols.toUShort(), applied.cols)
                    assertEquals(rows.toUShort(), applied.rows)
                }
                resizes.assertResize(80u, 24u)
                assertEquals(0L, wire.credits(resizes.channel), "RESIZE alone consumes no credit")
                var drained = 0
                withTimeout(WAIT) {
                    while (drained < WINDOW) {
                        drained += assertIs<ChannelEvent.Data>(resizes.receive()).bytes.size
                    }
                    assertEquals(WINDOW, drained)
                    resizes.assertResize(103u, 33u)
                    assertEquals(WINDOW.toLong(), wire.credits(resizes.channel))
                    val paint = assertIs<ChannelEvent.Data>(resizes.receive()).bytes
                    assertEquals(0x18.toByte(), paint.first())
                    assertEquals(WINDOW.toLong() + paint.size, wire.credits(resizes.channel))
                }
            }
        }

    @Test
    fun framedSubscriberRecoversFromBacklogWithANewFloorAndFreshDelta() =
        withWireCore {
            withWireSession { session, wire ->
                val address = program(session, "exec sleep 100").address
                val subscription = Events.subscribe(session, terminal = address)
                val initial = subscription.snapshot
                val flood = "x".repeat(64 * 1024)
                repeat(72) { n ->
                    TerminalLabelRpc.label(session, labels = mapOf("flood" to "$n$flood"), terminal = address)
                }
                assertTrue(ServerStatusRpc.status(session).pid > 0u)
                assertEquals(0L, wire.credits(), "slow subscriber must withhold credit during the flood")
                var floor = initial.seq
                var missed: MissedNotification? = null
                withTimeout(WAIT) {
                    while (missed == null) {
                        val next = subscription.receive()
                        val seq = assertNotNull(next.seq)
                        assertTrue(seq > floor, "a notification after the snapshot must advance $floor")
                        floor = seq
                        if (next is MissedNotification) missed = next
                    }
                }
                val snapshot = assertNotNull(missed).snapshot
                assertEquals(snapshot, subscription.snapshot)
                assertEquals(address, snapshot.terminals.single().address)
                assertTrue(
                    snapshot.terminals
                        .single()
                        .labels
                        .getValue("flood")
                        .endsWith(flood),
                )
                TerminalLabelRpc.label(session, labels = mapOf("flood" to "", "fresh" to "yes"), terminal = address)
                withTimeout(WAIT) {
                    while (true) {
                        val next = assertIs<LabelsEvent>(subscription.receive())
                        assertTrue(next.seq > floor, "stale or duplicate events cannot reappear after missed")
                        floor = next.seq
                        assertEquals(address, next.terminal)
                        if (next.labels["fresh"] == "yes") break
                    }
                }
            }
        }

    @Test
    fun reconnectTakesAFreshSnapshotAndRestartsCreditOnReusedChannelNumbers() =
        withWireCore {
            fun flood(marker: String) =
                "stty -echo; read -r go; " +
                    "head -c ${2 * WINDOW} /dev/zero | tr '\\0' y; printf '$marker'; read -r end"
            var previousSeq = 0uL
            var previousChannel = 0u
            withWireSession { session, wire ->
                val address = program(session, flood(DONE)).address
                repeat(8) { TerminalLabelRpc.label(session, mapOf("old" to "$it"), address) }
                val events = Events.subscribe(session)
                previousSeq = events.snapshot.seq
                assertEquals(
                    "7",
                    events.snapshot.terminals
                        .single()
                        .labels["old"],
                )
                val old = attach(session, address)
                previousChannel = old.channel
                old.write("go\n".encodeToByteArray())
                old.awaitInitialWindow()
                assertEquals(0L, wire.credits(old.channel))
                stopServer()
                withTimeout(WAIT) { while (!session.isClosed) delay(5) }
                assertFailsWith<SessionException> { old.write("stale\n".encodeToByteArray()) }
            }

            connect() // Register the restarted Core with the fixture, so teardown stops this instance too.
            withWireSession { session, wire ->
                val current = program(session, flood("|fresh|"))
                val events = Events.subscribe(session)
                assertTrue(events.snapshot.seq < previousSeq, "a new Core process restarts the event sequence")
                val freshRecord = events.snapshot.terminals.single { it.address == current.address }
                assertEquals("live", freshRecord.state)
                assertFalse("old" in freshRecord.labels)
                val stream = attach(session, current.address)
                assertEquals(previousChannel, stream.channel, "the numeric channel can recur on a new connection")
                stream.write("go\n".encodeToByteArray())
                stream.awaitInitialWindow()
                assertEquals(0L, wire.credits(stream.channel))
                val fresh = stream.readThrough("|fresh|", limit = 3 * WINDOW)
                assertEquals(2 * WINDOW, fresh.count { it == 'y'.code.toByte() })
                assertEquals(fresh.size.toLong(), wire.credits(stream.channel))
                TerminalLabelRpc.label(session, mapOf("new" to "yes"), current.address)
                val change = events.next<LabelsEvent>(current.address)
                assertEquals(mapOf("new" to "yes"), change.labels)
                assertTrue(change.seq > events.snapshot.seq)
                assertTrue(change.seq < previousSeq, "the previous connection's sequence floor must not apply")
            }
        }

    @Test
    fun recordingPeerProvesControlDirectionResizeBoundsAndCreditPayloads() =
        runBlocking {
            withScriptedWire { session, transport ->
                session.call("terminal.attach", JsonObject(mapOf("terminal" to JsonPrimitive("t1"))))
                val stream = assertNotNull(session.stream(7u))
                val maxGrid = byteArrayOf(-1, -1, 0x34, 0x12)
                val bytes = byteArrayOf(0, -1, 0x41)
                transport.respond(
                    frame(0u, 3, maxGrid) + frame(0u, 4, byteArrayOf(1)) + frame(0u, 5, "{}".encodeToByteArray()) +
                        frame(7u, 1, byteArrayOf(-1, -1, -1, -1)) + frame(7u, 4, byteArrayOf(1)) +
                        frame(7u, 5, "{}".encodeToByteArray()) + frame(7u, 3, maxGrid) + frame(7u, 0, bytes),
                )
                stream.assertResize(UShort.MAX_VALUE, 0x1234u)
                assertContentEquals(bytes, assertIs<ChannelEvent.Data>(stream.receive()).bytes)
                val credit = transport.framesSent().single { it.channel == 7u }
                assertEquals(1, credit.kind.toInt())
                assertContentEquals(byteArrayOf(3, 0, 0, 0), credit.payload)
                assertEquals(JsonObject(emptyMap()), session.call("barrier"))
                stream.focus(true)
                stream.focus(false)
                stream.displayFacts(Display(cell = OptionalNullable.Value(listOf(0u, UInt.MAX_VALUE))))
                val controls = transport.framesSent().filter { it.channel == 7u && it.kind.toInt() in 4..5 }
                assertEquals(listOf(4, 4, 5), controls.map { it.kind.toInt() })
                assertContentEquals(byteArrayOf(1), controls[0].payload)
                assertContentEquals(byteArrayOf(0), controls[1].payload)
                assertEquals(
                    Json.parseToJsonElement("""{"cell":[0,4294967295]}"""),
                    Json.parseToJsonElement(controls[2].payload.decodeToString()),
                )

                transport.respond(frame(7u, 3, maxGrid + byteArrayOf(0)))
                val failure = assertFailsWith<SessionException> { stream.receive() }
                assertTrue(failure.message.orEmpty().contains("resize of 5 bytes"), "$failure")
            }
        }

    @Test
    fun recordingPeerProvesQueueBoundAndResizeCoalescingWithoutBlockingOtherChannels() =
        runBlocking {
            withScriptedWire(limits = SessionLimits(maxBufferedStreamBytes = 4)) { session, transport ->
                session.call("terminal.attach")
                session.call("events.subscribe")
                val stalled = assertNotNull(session.stream(7u))
                val other = assertNotNull(session.stream(8u))
                val tooLargeForQueue = byteArrayOf(1, 2, 3, 4, 5)
                transport.respond(
                    frame(7u, 3, byteArrayOf(80, 0, 24, 0)) +
                        frame(7u, 3, byteArrayOf(90, 0, 29, 0)) + frame(7u, 0, tooLargeForQueue),
                )
                assertEquals(JsonObject(emptyMap()), session.call("barrier"))
                stalled.assertResize(90u, 29u)
                assertContentEquals(tooLargeForQueue, assertIs<ChannelEvent.Data>(stalled.receive()).bytes)

                val otherBytes = byteArrayOf(6, 7)
                transport.respond(
                    frame(7u, 0, tooLargeForQueue) + frame(7u, 0, byteArrayOf(8)) + frame(8u, 0, otherBytes),
                )
                assertEquals(JsonObject(emptyMap()), session.call("barrier"))
                val overflow = assertFailsWith<SessionException> { stalled.receive() }
                assertTrue(overflow.message.orEmpty().contains("exceeded its 4-byte buffer"), "$overflow")
                assertContentEquals(otherBytes, assertIs<ChannelEvent.Data>(other.receive()).bytes)
                val credits = transport.framesSent().filter { it.kind.toInt() == 1 }
                assertEquals(listOf(7u, 8u), credits.map { it.channel })
                assertContentEquals(byteArrayOf(5, 0, 0, 0), credits[0].payload)
                assertContentEquals(byteArrayOf(2, 0, 0, 0), credits[1].payload)
            }
        }

    @Test
    fun recordingPeerProvesMissedDropsEqualAndOlderEventsBeforeTheNextDelta() =
        runBlocking {
            withScriptedWire { session, transport ->
                val subscription = Events.subscribe(session)

                fun removed(seq: Int) =
                    """{"jsonrpc":"2.0","method":"event","params":{"seq":$seq,"type":"removed","terminal":"t$seq","data":{}}}"""
                val missed = """{"jsonrpc":"2.0","method":"missed","params":{"seq":10,"terminals":[]}}"""
                val notices = listOf(removed(2), missed, removed(9), removed(10), removed(11))
                val bytes = notices.joinToString("\n", postfix = "\n").encodeToByteArray()
                transport.respond(
                    frame(8u, 0, bytes.copyOfRange(0, 41)) + frame(8u, 0, bytes.copyOfRange(41, bytes.size)),
                )
                assertEquals("t2", assertIs<RemovedEvent>(subscription.receive()).terminal)
                val replacement = assertIs<MissedNotification>(subscription.receive())
                assertEquals(10uL, replacement.snapshot.seq)
                assertEquals(replacement.snapshot, subscription.snapshot)
                assertEquals("t11", assertIs<RemovedEvent>(subscription.receive()).terminal)
            }
        }

    @Test
    fun dataAndCloseDistinguishBinaryTrafficDetachAndProgramExit() =
        withWireCore {
            withWireSession { session, wire ->
                val body =
                    """
                    stty raw -echo
                    printf '|scrollback|\r\n'
                    i=0; while [ ${'$'}i -lt 32 ]; do printf 'row\r\n'; i=${'$'}((i+1)); done
                    printf '\033]0;proof-paint-title\007\033[?9001h'
                    ${status("state=working")}; printf '$READY'
                    od -An -tx1 -N3; printf '\000\377\102'; exit 23
                    """.trimIndent()
                val address = program(session, body).address
                val detached = attach(session, address)
                val paint = detached.readThrough(READY)
                assertEquals(0x18.toByte(), paint.first())
                detached.close()
                assertNull(assertIs<ChannelEvent.Closed>(detached.receive()).reason)
                val detach = wire.frames(detached.channel, 2).single()
                assertContentEquals(ByteArray(0), detach)
                assertEquals("live", TerminalGetRpc.get(session, address).state)
                assertFailsWith<SessionException> { detached.write(byteArrayOf(1)) }

                val reply = TerminalAttachRpc.attach(session, 80u, 24u, address, history = Optional.Value(40uL))
                val running = assertNotNull(session.stream(reply.channel))
                val current = running.readThrough("\u001b]7501;state=working").decodeToString()
                assertTrue(READY in current)
                assertTrue("|scrollback|" in current)
                assertTrue("\u001b]2;proof-paint-title" in current)
                assertTrue("\u001b[?9001h" in current)
                val keys = byteArrayOf(0xff.toByte(), 0, 0x41)
                running.write(keys)
                wire.assertSingleInput(running.channel, kind = 0, keys)
                val bytes = running.readThrough("ff 00 41")
                val tail = ByteArrayOutputStream().apply { write(bytes) }
                val reason =
                    withTimeout(WAIT) {
                        while (true) {
                            when (val next = running.receive()) {
                                is ChannelEvent.Data -> tail.write(next.bytes)
                                is ChannelEvent.Closed -> return@withTimeout assertNotNull(next.reason)
                                else -> error("unexpected event before exit: $next")
                            }
                        }
                        error("unreachable")
                    }
                assertContentEquals(byteArrayOf(0, 0xff.toByte(), 0x42), tail.toByteArray().takeLast(3).toByteArray())
                assertEquals("exited", reason.reason)
                assertEquals(23, reason.exitCode)
                assertNull(reason.signal)
                assertEquals(JsonNull, reason.payload["signal"])
                val record = TerminalGetRpc.get(session, address)
                assertEquals(OptionalNullable.Value(assertNotNull(reason.finishedMs)), record.finishedMs)
                assertEquals("finished", record.state)
                assertTrue(wire.frames(running.channel, 2).isEmpty(), "program exit is not viewer detach")
                assertFailsWith<SessionException> { running.write(keys) }
            }
        }
}

private typealias WireBlock = suspend (HerdrSession, OutgoingWire) -> Unit

private fun withWireCore(
    env: Map<String, String> = emptyMap(),
    block: suspend PinnedCoreFixture.() -> Unit,
) = PinnedCoreFixture.start(mapOf("HC_FOREGROUND_MS" to "60000", "HC_HEARTBEAT_MS" to "60000") + env).use { core ->
    runBlocking { withTimeout(60_000) { core.block() } }
}

private suspend fun PinnedCoreFixture.withWireSession(block: WireBlock) {
    val wire = OutgoingWire(LocalProcessTransport.start(transportConfig()))
    val session = HerdrSession.connect(wire, framed = true)
    try {
        wire.beginFrames()
        block(session, wire)
    } finally {
        session.close()
    }
}

private suspend fun program(
    session: HerdrSession,
    script: String,
    on: OptionalNullable<String> = OptionalNullable.Omitted,
): RunResult = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", script)), on = on)

private suspend fun attach(
    session: HerdrSession,
    address: String,
    cols: UShort = 80u,
    rows: UShort = 24u,
    confirmedObserver: Boolean = false,
): ChannelStream {
    val reply =
        TerminalAttachRpc.attach(
            session,
            cols,
            rows,
            address,
            observe = Optional.Value(confirmedObserver),
            resizeNotifications = Optional.Value(confirmedObserver),
        )
    assertEquals(confirmedObserver, reply.resizeNotifications)
    return assertNotNull(session.stream(reply.channel))
}

private fun status(body: String) = """printf '\033]7501;$body\033\\'"""

private suspend inline fun <reified T : TerminalEventNotification> EventSubscription.next(address: String): T =
    withTimeout(WAIT) {
        while (true) {
            val next = receive()
            if (next is T) {
                assertEquals(address, next.terminal)
                return@withTimeout next
            }
        }
        error("unreachable")
    }

private suspend fun ChannelStream.assertResize(
    cols: UShort,
    rows: UShort,
) {
    val resize = assertIs<ChannelEvent.Resize>(withTimeout(WAIT) { receive() })
    assertEquals(cols, resize.cols)
    assertEquals(rows, resize.rows)
}

private suspend fun ChannelStream.awaitInitialWindow() =
    withTimeout(WAIT) {
        while (bufferedByteCount < WINDOW) delay(5)
        assertEquals(WINDOW, bufferedByteCount)
    }

private suspend fun ChannelStream.closeEvent(): ChannelEvent.Closed =
    withTimeout(WAIT) {
        while (true) {
            val next = receive()
            if (next is ChannelEvent.Closed) return@withTimeout next
        }
        error("unreachable")
    }

private suspend fun ChannelStream.readThrough(
    marker: String,
    limit: Int = WINDOW,
): ByteArray =
    withTimeout(WAIT) {
        val bytes = ByteArrayOutputStream()
        var suffix = ""
        while (true) {
            val chunk = assertIs<ChannelEvent.Data>(receive(), "expected DATA while waiting for $marker").bytes
            bytes.write(chunk)
            assertTrue(bytes.size() <= limit, "more than $limit bytes without $marker")
            val search = suffix + chunk.decodeToString()
            if (marker in search) return@withTimeout bytes.toByteArray()
            suffix = search.takeLast(marker.length - 1)
        }
        error("unreachable")
    }

private class OutgoingWire(
    private val delegate: ByteStreamTransport,
) : ByteStreamTransport by delegate {
    private val bytes = ByteArrayOutputStream()
    private var framed = false

    fun beginFrames() = synchronized(bytes) { framed = true }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val count = delegate.write(source, offset, length)
        synchronized(bytes) { if (framed) bytes.write(source, offset, count) }
        return count
    }

    fun frames(
        channel: UInt?,
        kind: Int,
    ): List<ByteArray> =
        synchronized(bytes) {
            val input = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
            buildList {
                while (input.hasRemaining()) {
                    val actualChannel = input.int.toUInt()
                    val actualKind = input.get().toUByte().toInt()
                    val size = input.int
                    if ((channel == null || actualChannel == channel) && actualKind == kind) {
                        add(ByteArray(size).also(input::get))
                    } else {
                        input.position(input.position() + size)
                    }
                }
            }
        }

    fun credits(channel: UInt? = null) =
        frames(channel, 1).sumOf {
            assertEquals(4, it.size)
            ByteBuffer
                .wrap(it)
                .order(ByteOrder.LITTLE_ENDIAN)
                .int
                .toUInt()
                .toLong()
        }

    fun assertSingleInput(
        channel: UInt,
        kind: Int,
        payload: ByteArray,
    ) {
        val otherKind = if (kind == 0) 6 else 0
        assertTrue(frames(channel, otherKind).isEmpty(), "expected kind $kind, but the SDK sent kind $otherKind")
        assertContentEquals(payload, frames(channel, kind).single())
    }
}

private suspend fun withScriptedWire(
    limits: SessionLimits = SessionLimits(),
    block: suspend (HerdrSession, ScriptedTransport) -> Unit,
) = withTimeout(WAIT) {
    val transport =
        ScriptedTransport { request, _ ->
            val id = request.requestId()
            val result =
                when (val method = request.methodName()) {
                    "hello" -> return@ScriptedTransport plainResult(id, helloResult(framed = true))
                    "terminal.attach" -> """{"channel":7,"terminal":{},"resize_notifications":true}"""
                    "events.subscribe" -> """{"seq":1,"terminals":[],"channel":8}"""
                    "barrier" -> "{}"
                    else -> error("unexpected RPC $method")
                }
            frame(0u, 0, """{"jsonrpc":"2.0","id":$id,"result":$result}""".encodeToByteArray())
        }
    val session = HerdrSession.connect(transport, framed = true, limits = limits)
    try {
        block(session, transport)
    } finally {
        session.close()
    }
}

private fun frame(
    channel: UInt,
    kind: Int,
    bytes: ByteArray,
): ByteArray =
    ByteBuffer
        .allocate(9 + bytes.size)
        .order(ByteOrder.LITTLE_ENDIAN)
        .putInt(channel.toInt())
        .put(kind.toByte())
        .putInt(bytes.size)
        .put(bytes)
        .array()

private fun withDowngradeRoute(block: suspend (HerdrSession, OutgoingWire, Path) -> Unit) =
    PinnedCoreFixture.start().use { peer ->
        peer.connect().callJson(1, "hello")
        withWireCore {
            val downgrade = scratch.resolve("legacy")
            val route = fixtureRoute(peer, downgrade)
            withWireSession { session, wire ->
                MachineAddRpc.add(
                    session,
                    name = OptionalNullable.Value("peer"),
                    via = OptionalNullable.Value(route.toString()),
                )
                MachineConnectRpc.connect(session, "peer")
                block(session, wire, downgrade)
            }
        }
    }

private fun PinnedCoreFixture.fixtureRoute(
    peer: PinnedCoreFixture,
    downgrade: Path,
): Path {
    val config = peer.transportConfig()
    val script = scratch.resolve("peer-route")
    val exports =
        listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
            .joinToString("\n") { "export $it='${config.environment.getValue(it)}'" }
    Files.writeString(
        script,
        """#!/bin/sh
        |$exports
        |cd "${'$'}HOME"
        |exec python3 - '${config.executable}' '$downgrade' 3<&0 <<'PY'
        |import json, os, pathlib, select, subprocess, sys
        |
        |legacy = pathlib.Path(sys.argv[2])
        |downgraded = legacy.exists()
        |child = subprocess.Popen([sys.argv[1], 'connect'], stdin=3, stdout=subprocess.PIPE, bufsize=0)
        |try:
        |    line = child.stdout.readline()
        |    if not line:
        |        sys.exit(1)
        |    reply = json.loads(line)
        |    if downgraded:
        |        features = reply['result']['features']
        |        features.remove('automatic_input')
        |        features.remove('resize_notifications')
        |    sys.stdout.buffer.write(json.dumps(reply).encode() + b'\n')
        |    sys.stdout.buffer.flush()
        |    while legacy.exists() == downgraded:
        |        if select.select([child.stdout], [], [], 0.05)[0]:
        |            chunk = os.read(child.stdout.fileno(), 65536)
        |            if not chunk:
        |                break
        |            sys.stdout.buffer.write(chunk)
        |            sys.stdout.buffer.flush()
        |finally:
        |    child.terminate()
        |    child.wait(timeout=5)
        |PY
        |
        """.trimMargin(),
    )
    Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"))
    return script
}
