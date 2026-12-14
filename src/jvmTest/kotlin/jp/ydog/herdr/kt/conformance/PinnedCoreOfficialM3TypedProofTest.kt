package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.EventNotification
import jp.ydog.herdr.kt.events.EventSubscription
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.ForegroundEvent
import jp.ydog.herdr.kt.events.HeartbeatNotification
import jp.ydog.herdr.kt.events.LabelsEvent
import jp.ydog.herdr.kt.events.MissedNotification
import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.Status
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreOfficialM3TypedProofTest {
    @Test
    fun typedStatusKeepsWordsAndTurnsAndResetsOnExit(): Unit =
        runBlocking {
            withCore { core, session ->
                val terminal =
                    core.runShell(
                        session,
                        STATUS_SCRIPT +
                            "r state=idle; w a; r state=working:app=fake:progress=40; w b; " +
                            "r state=done:msg=QWxsIGRvbmU=; w c; r state=working; w d; exit 3",
                    )
                val idle = session.awaitTerminal(terminal) { it.statusWord() == "idle" }
                assertEquals(Optional.Value(0uL), idle.turn, "idle did not start a turn")
                assertEquals(Optional.Value(true), idle.reported, "the program reported a status")

                core.touch("a")
                val working = session.awaitTerminal(terminal) { it.statusWord() == "working" }
                assertEquals(
                    OptionalNullable.Value(
                        Status(
                            "working",
                            app = Optional.Value("fake"),
                            progress = OptionalNullable.Value(40u.toUByte()),
                        ),
                    ),
                    working.status,
                    "working preserves the app and percentage",
                )

                core.touch("b")
                val done = session.awaitTerminal(terminal) { it.statusWord() == "done" }
                assertEquals(
                    OptionalNullable.Value(Status("done", msg = Optional.Value("All done"))),
                    done.status,
                    "done decodes the message and replaces the previous report",
                )
                assertEquals(Optional.Value(1uL), done.turn, "done ended the first turn")

                core.touch("c")
                session.awaitTerminal(terminal) { it.statusWord() == "working" }
                core.touch("d")
                val finished = session.awaitTerminal(terminal) { it.state == "finished" }
                assertEquals(OptionalNullable.Null, finished.status, "exit resets status to explicit null")
                assertEquals(Optional.Value(2uL), finished.turn, "exit ended the second turn")
                assertEquals(OptionalNullable.Value(3), finished.exitCode, "the program exited with code 3")
            }
        }

    @Test
    fun typedStatusSurvivesCoreCrashWithoutRecountingTheTurn(): Unit =
        runBlocking {
            PinnedCoreFixture.start().use { core ->
                val daemon = core.startOwnedCore()
                val (terminal, done) =
                    core.withFramedSession { session ->
                        val pid = ServerStatusRpc.status(session).pid
                        assertEquals(daemon.pid().toUInt(), pid, "the SDK reached the owned Core")
                        val terminal =
                            core.runShell(session, STATUS_SCRIPT + "r state=working; w a; r state=done; exec cat")
                        session.awaitTerminal(terminal) { it.statusWord() == "working" }
                        core.touch("a")
                        val done = session.awaitTerminal(terminal) { it.statusWord() == "done" }
                        assertEquals(Optional.Value(1uL), done.turn, "exactly one turn ended before the crash")
                        val statusMs = assertIs<OptionalNullable.Value<ULong>>(done.statusMs).value
                        assertTrue(statusMs >= done.createdMs, "the reported timestamp is at or after creation")
                        daemon.destroyForcibly()
                        assertTrue(daemon.waitFor(10, TimeUnit.SECONDS), "the killed Core exited")
                        assertEquals(137, daemon.exitValue(), "the owned Core died from SIGKILL")
                        terminal to done
                    }
                core.withFramedSession { session ->
                    val pid = ServerStatusRpc.status(session).pid
                    assertNotEquals(daemon.pid().toUInt(), pid, "the SDK reached a new Core")
                    val restored = TerminalGetRpc.get(session, terminal)
                    assertEquals(done.status, restored.status, "the new Core preserved the done report")
                    assertEquals(Optional.Value(1uL), restored.turn, "the new Core did not count the old turn again")
                    assertEquals(done.statusMs, restored.statusMs, "the new Core did not move the status timestamp")
                }
            }
        }

    @Test
    fun slowFramedSubscriberRecoversWithWholeEventLines(): Unit =
        runBlocking {
            withCore(mapOf("HC_HEARTBEAT_MS" to "120000", "HC_FOREGROUND_MS" to "120000")) { core, session ->
                val terminal = core.runShell(session, "exec cat")
                val subscription = Events.subscribe(session, terminal = terminal)
                assertEquals(listOf(terminal), subscription.snapshot.terminals.map { it.address })
                TerminalLabelRpc.label(session, mapOf(FLOOD to "ready"), terminal)
                assertLabel(terminal, "ready", subscription.nextLabelOrMissed())

                val labels = List(FLOOD_COUNT) { "$it:${"x".repeat(FLOOD_LABEL_BYTES)}" }
                for (label in labels) {
                    TerminalLabelRpc.label(session, mapOf(FLOOD to label), terminal)
                }
                val latest = TerminalGetRpc.get(session, terminal).labels[FLOOD]
                assertTrue(latest == labels.last(), "Core applied the flood")

                for (label in labels.take(LINES_RETAINED)) {
                    assertLabel(terminal, label, subscription.nextLabelOrMissed())
                }
                val missed =
                    assertIs<MissedNotification>(subscription.nextLabelOrMissed(), "the slow reader fell behind")
                assertEquals(missed.snapshot, subscription.snapshot, "the missed snapshot replaced the initial one")
                val snapshot = missed.snapshot.terminals.single()
                assertEquals(terminal, snapshot.address)
                assertTrue(snapshot.labels[FLOOD] in labels, "the missed snapshot contains an intact flood label")

                TerminalLabelRpc.label(session, mapOf(FLOOD to "recovered"), terminal)
                val recovered = subscription.awaitRecoveredLabel(terminal, labels)
                assertTrue(recovered.seq > missed.seq, "the same subscriber received new events after the gap")
            }
        }

    @Test
    fun realRelayKeepsChargedBytesBeforeResize(): Unit =
        runBlocking {
            withCore { peer, remote ->
                val terminal =
                    peer.runShell(
                        remote,
                        STATUS_SCRIPT +
                            "w flood; head -c $OLD_BYTES /dev/zero | tr '\\000' X; printf '%s' '$OLD_END'; " +
                            "w fresh; printf '%s' '$FRESH_PAINT'; exec cat",
                    )
                val viewer = TerminalAttachRpc.attach(remote, 80u, 24u, terminal)
                val active = assertNotNull(remote.stream(viewer.channel))
                withCore { desk, local ->
                    val bridge = desk.installBridge(peer)
                    MachineAddRpc.add(
                        local,
                        name = OptionalNullable.Value(PEER),
                        via = OptionalNullable.Value(bridge.toString()),
                    )
                    assertEquals("connected", MachineConnectRpc.connect(local, PEER).state)
                    val address = "$PEER/$terminal"
                    val reply =
                        TerminalAttachRpc.attach(
                            local,
                            80u,
                            24u,
                            address,
                            observe = Optional.Value(true),
                            resizeNotifications = Optional.Value(true),
                        )
                    assertTrue(reply.resizeNotifications, "the relay negotiated observer resize announcements")
                    val observer = assertNotNull(local.stream(reply.channel))
                    assertGrid(80u, 24u, observer.receive())

                    peer.touch("flood")
                    val upstream = desk.awaitFile("old-bytes").toInt()
                    assertTrue(upstream > INITIAL_WINDOW, "the peer spent more than the desk's uncredited window")
                    active.resize(90u, 30u)
                    desk.awaitFile("new-grid")
                    // This remote reply came through the same relay after it read the resize.
                    val resized = TerminalGetRpc.get(local, address)
                    assertEquals(90u.toUShort() to 30u.toUShort(), resized.cols to resized.rows)

                    observer.assertOldBytesBeforeResize()
                    assertIs<ChannelEvent.Data>(observer.receive(), "the resize is followed by the replacement paint")
                    peer.touch("fresh")
                    observer.awaitPaint(FRESH_PAINT)
                }
            }
        }

    private companion object {
        const val DEADLINE_MS = 45_000L
        const val FLOOD = "flood"
        const val FLOOD_LABEL_BYTES = 60_000
        const val FLOOD_COUNT = 82

        // Four lines fill most of 256 KiB. Backlog recovery must finish the fifth line too.
        const val LINES_RETAINED = 5
        const val PEER = "relay-peer"
        const val INITIAL_WINDOW = 256 * 1024
        const val OLD_BYTES = INITIAL_WINDOW + 64 * 1024
        const val OLD_END = "|old-end|"
        const val FRESH_PAINT = "|fresh-paint|"
        const val STATUS_SCRIPT =
            """r(){ printf '\033]7501;%s\033\\' "$1"; }; w(){ while [ ! -f "$1" ]; do sleep 0.02; done; }; """

        suspend fun withCore(
            environment: Map<String, String> = emptyMap(),
            block: suspend (PinnedCoreFixture, HerdrSession) -> Unit,
        ) {
            PinnedCoreFixture.start(environment).use { core ->
                core.withFramedSession { session -> block(core, session) }
            }
        }

        suspend fun <T> PinnedCoreFixture.withFramedSession(block: suspend (HerdrSession) -> T): T {
            val transport = LocalProcessTransport.start(transportConfig())
            return try {
                withTimeout(DEADLINE_MS) {
                    val session = HerdrSession.connect(transport, framed = true)
                    try {
                        block(session)
                    } finally {
                        session.close()
                    }
                }
            } finally {
                transport.close()
            }
        }

        suspend fun PinnedCoreFixture.runShell(
            session: HerdrSession,
            script: String,
        ): String =
            TerminalRunRpc
                .run(
                    session,
                    argv = Optional.Value(listOf("/bin/sh", "-c", script)),
                    cwd = OptionalNullable.Value(scratch.toString()),
                ).address

        fun Terminal.statusWord(): String? = (status as? OptionalNullable.Value)?.value?.state

        suspend fun HerdrSession.awaitTerminal(
            terminal: String,
            reached: (Terminal) -> Boolean,
        ): Terminal {
            var record = TerminalGetRpc.get(this, terminal)
            while (!reached(record)) {
                delay(20)
                record = TerminalGetRpc.get(this, terminal)
            }
            return record
        }

        suspend fun PinnedCoreFixture.startOwnedCore(): Process {
            val config = transportConfig()
            val log = scratch.resolve("owned-core.log")
            val process =
                ProcessBuilder(config.executable, "serve")
                    .directory(scratch.toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(log.toFile())
                    .apply {
                        environment().clear()
                        environment().putAll(config.environment)
                    }.start()
            val endpoints = Path.of(config.environment.getValue("XDG_RUNTIME_DIR"), "herdr-core")
            val socket = endpoints.resolve("${config.environment.getValue("HC_SESSION")}.sock")
            try {
                withTimeout(DEADLINE_MS) {
                    while (!Files.exists(socket)) {
                        check(process.isAlive) { "owned Core exited before binding: ${Files.readString(log)}" }
                        delay(20)
                    }
                }
                return process
            } catch (failure: Throwable) {
                process.destroyForcibly()
                throw failure
            }
        }

        fun PinnedCoreFixture.installBridge(peer: PinnedCoreFixture): Path {
            val config = peer.transportConfig()
            val keys = setOf("HOME", "PATH", "HC_SESSION", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME")
            val environment = config.environment.filterKeys { it in keys }.mapValues { JsonPrimitive(it.value) }
            val command = JsonArray((listOf(config.executable) + config.arguments).map(::JsonPrimitive))
            val script =
                """
                |#!/usr/bin/env python3
                |peer_argv = $command
                |peer_env = ${JsonObject(environment)}
                |$RELAY_BRIDGE
                """.trimMargin()
            val bridge = scratch.resolve("bridge")
            Files.writeString(bridge, script)
            Files.setPosixFilePermissions(bridge, PosixFilePermissions.fromString("rwx------"))
            return bridge
        }

        suspend fun PinnedCoreFixture.awaitFile(name: String): String {
            val marker = scratch.resolve(name)
            while (!Files.exists(marker)) delay(20)
            return Files.readString(marker)
        }

        fun assertGrid(
            cols: UShort,
            rows: UShort,
            event: ChannelEvent,
        ) {
            val resize = assertIs<ChannelEvent.Resize>(event, "the relay announced the grid")
            assertEquals(cols to rows, resize.cols to resize.rows)
        }

        suspend fun ChannelStream.assertOldBytesBeforeResize() {
            val before = ByteArrayOutputStream()
            while (true) {
                val event = receive()
                if (event is ChannelEvent.Resize) {
                    assertGrid(90u, 30u, event)
                    break
                }
                before.write(assertIs<ChannelEvent.Data>(event, "the observer stayed open through the resize").bytes)
            }
            val text = before.toString(Charsets.UTF_8)
            val end = text.takeLast(OLD_END.length)
            val bytes = text.dropLast(OLD_END.length).takeLastWhile { it == 'X' }.length
            assertEquals(OLD_BYTES to OLD_END, bytes to end, "all charged old bytes precede the resize boundary")
        }

        suspend fun ChannelStream.awaitPaint(marker: String) {
            val paint = ByteArrayOutputStream()
            while (marker !in paint.toString(Charsets.UTF_8)) {
                paint.write(assertIs<ChannelEvent.Data>(receive(), "the same observer received new paint").bytes)
            }
        }

        suspend fun EventSubscription.nextLabelOrMissed(): EventNotification {
            while (true) {
                when (val event = receive()) {
                    is ForegroundEvent, is HeartbeatNotification -> Unit
                    else -> return event
                }
            }
        }

        fun assertLabel(
            terminal: String,
            value: String,
            event: EventNotification,
        ) {
            val label = assertIs<LabelsEvent>(event, "the stream delivered a whole label event")
            assertEquals(terminal, label.terminal)
            val key = value.take(12)
            assertTrue(label.labels[FLOOD] == value, "the label event preserved the entire payload for $key")
        }

        suspend fun EventSubscription.awaitRecoveredLabel(
            terminal: String,
            floodLabels: List<String>,
        ): LabelsEvent {
            while (true) {
                val event =
                    assertIs<LabelsEvent>(nextLabelOrMissed(), "the stream delivered a whole label event after missed")
                assertEquals(terminal, event.terminal)
                val value = event.labels[FLOOD]
                if (value == "recovered") return event
                assertTrue(value in floodLabels, "each queued label after the gap is intact")
            }
        }

        // The relay normally runs equal windows on both hops. Add upstream credit only, to leave
        // charged DATA queued at the desk. The proxy forwards the peer's DATA and RESIZE verbatim.
        val RELAY_BRIDGE =
            """
            import json, struct, subprocess, sys, threading
            from pathlib import Path

            desk_in, desk_out = sys.stdin.buffer, sys.stdout.buffer
            peer = subprocess.Popen(peer_argv, env=peer_env, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
            hello = desk_in.readline()
            peer.stdin.write(hello)
            peer.stdin.flush()
            desk_out.write(peer.stdout.readline())
            desk_out.flush()
            if not json.loads(hello)['params'].get('framed'):
                peer.stdin.close()
                sys.exit(peer.wait())

            header = struct.Struct('<IBI')
            write_lock = threading.Lock()
            def frames(source):
                while raw := source.read(header.size):
                    channel, kind, length = header.unpack(raw)
                    payload = source.read(length)
                    if len(payload) != length:
                        raise EOFError('partial frame')
                    yield channel, kind, raw + payload, payload

            def send_to_peer(frame):
                with write_lock:
                    peer.stdin.write(frame)
                    peer.stdin.flush()

            def upload():
                try:
                    for _, _, frame, _ in frames(desk_in):
                        send_to_peer(frame)
                finally:
                    with write_lock:
                        peer.stdin.close()

            def note(name, text):
                path = Path(__file__).with_name(name)
                temporary = path.with_suffix('.tmp')
                temporary.write_text(text)
                temporary.replace(path)

            threading.Thread(target=upload, daemon=True).start()
            observer, total, tail = None, 0, b''
            end = b'$OLD_END'
            for channel, kind, frame, payload in frames(peer.stdout):
                desk_out.write(frame)
                desk_out.flush()
                if kind == 3 and observer is None:
                    observer = channel
                    send_to_peer(header.pack(channel, 1, 4) + struct.pack('<I', $INITIAL_WINDOW))
                elif channel == observer and kind == 0:
                    total += len(payload)
                    if end in tail + payload and not Path(__file__).with_name('old-bytes').exists():
                        note('old-bytes', str(total))
                    tail = (tail + payload)[1-len(end):]
                elif channel == observer and kind == 3 and payload == struct.pack('<HH', 90, 30):
                    note('new-grid', '')
            peer.wait()
            """.trimIndent()
    }
}
