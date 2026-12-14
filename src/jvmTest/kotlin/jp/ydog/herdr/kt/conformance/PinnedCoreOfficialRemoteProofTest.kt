package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.CreatedEvent
import jp.ydog.herdr.kt.events.EventSubscription
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.FinishedEvent
import jp.ydog.herdr.kt.events.RemovedEvent
import jp.ydog.herdr.kt.events.StatusEvent
import jp.ydog.herdr.kt.rpc.generated.Children
import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineListRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRenameRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerRestartRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.rpc.generated.WaitResult
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.readTextUntil
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreOfficialRemoteProofTest {
    @Test
    fun remoteTerminalRpcKeepsAddressesNamesAndExitResults() =
        withPair { pair, desk, peer ->
            val here = runProgram(desk, "exec cat")
            val remote =
                TerminalRunRpc
                    .run(
                        desk,
                        on = OptionalNullable.Value(PEER),
                        name = OptionalNullable.Value("echo"),
                        argv = shell("""pwd; while IFS= read -r line; do printf 'got-%s\n' "${'$'}line"; done"""),
                    ).address
            assertEquals("$PEER/t1", remote)
            assertEquals(listOf("t1"), addresses(peer.session))
            assertEquals(listOf(here, remote), addresses(desk))
            eventually("remote working directory in terminal.read") {
                pair.peerDirectory.toString() in TerminalReadRpc.read(desk, remote).text
            }
            TerminalSendRpc.send(desk, "$PEER/echo", "hello")
            eventually("remote program receives send by name") {
                "got-hello" in TerminalReadRpc.read(desk, "$PEER/echo").text
            }
            assertEquals(OptionalNullable.Value("echo"), TerminalGetRpc.get(desk, remote).name)

            val ends = runProgram(desk, "exit 3", PEER)
            val result = TerminalWaitRpc.wait(desk, terminal = OptionalNullable.Value(ends))
            assertEquals(ends, result.terminal)
            assertEquals(OptionalNullable.Value(3), result.exitCode)

            pair.restartPeer(peer)
            assertTrue("got-hello" in TerminalReadRpc.read(desk, remote).text)
            assertEquals("finished", TerminalKillRpc.kill(desk, remote).state)
            assertEquals(remote, TerminalRmRpc.rm(desk, remote).removed)
            assertRpcKind("machine_unknown") { TerminalReadRpc.read(desk, "nope/t1") }
        }

    @Test
    fun remoteEventsKeepAddressSequenceAndOriginTimestamp() =
        withPair { _, desk, peer ->
            val all = Events.subscribe(desk)
            val address = runProgram(desk, "${status("working")}; IFS= read -r line; ${status("idle")}; exec cat", PEER)
            val created = all.awaitEvent<CreatedEvent> { it.terminal == address }
            assertEquals(address, created.record.address)
            all.awaitEvent<StatusEvent> { it.terminal == address && it.status?.state == "working" }
            TerminalSendRpc.send(desk, address, "next", force = Optional.Value(true))
            val idle = all.awaitEvent<StatusEvent> { it.terminal == address && it.status?.state == "idle" }
            assertTrue(idle.seq > created.seq)

            val one = Events.subscribe(desk, terminal = address)
            val snapshot = one.snapshot.terminals.single()
            assertEquals(address, snapshot.address)
            assertEquals("idle", snapshot.status.value().state)
            val remoteTimestamp = TerminalGetRpc.get(peer.session, peerAddress(address)).statusMs.value()
            assertEquals(OptionalNullable.Value(remoteTimestamp), snapshot.statusMs)
            TerminalKillRpc.kill(desk, address)
            one.awaitEvent<FinishedEvent> { it.terminal == address }
        }

    @Test
    fun remoteRenameChangesSubscriberAddressesWithoutLosingStatus() =
        withPair { _, desk, peer ->
            val program = "${status("working")}; IFS= read -r line; ${status("blocked")}; exec cat"
            val address = runProgram(desk, program, PEER)
            eventually("working status mirrored") {
                TerminalGetRpc
                    .get(desk, address)
                    .status
                    .valueOrNull()
                    ?.state == "working"
            }
            val events = Events.subscribe(desk)
            MachineRenameRpc.rename(desk, PEER, "renamed")
            val renamed = "renamed/${peerAddress(address)}"
            val removed = events.awaitEvent<RemovedEvent> { it.terminal == address }
            val created = events.awaitEvent<CreatedEvent> { it.terminal == renamed }
            assertTrue(removed.seq < created.seq)
            assertEquals(renamed, created.record.address)
            assertEquals(
                "working",
                created.record.status
                    .value()
                    .state,
            )
            val filtered = Events.subscribe(desk, terminal = renamed)
            assertEquals(
                renamed,
                filtered.snapshot.terminals
                    .single()
                    .address,
            )
            TerminalSendRpc.send(peer.session, peerAddress(address), "next", force = Optional.Value(true))
            val changed = filtered.awaitEvent<StatusEvent> { it.status?.state == "blocked" }
            assertEquals(renamed, changed.terminal)
        }

    @Test
    fun remoteAttachDeliversInputSizeDetachAndProgramClose() =
        withPair { _, desk, peer ->
            val program = "echo ready; IFS= read -r line; echo got-\$line; IFS= read -r line; exit 7"
            val address = runProgram(desk, program, PEER)
            val there = peerAddress(address)
            val original = grid(peer.session, there)
            val first = attach(desk, address, 100u, 30u)
            first.readTextUntil("ready")
            assertEquals(100u.toUShort() to 30u.toUShort(), grid(peer.session, there))
            first.write("hi\r".encodeToByteArray())
            first.readTextUntil("got-hi")
            first.close()
            eventually("detached remote viewer relinquishes size") { grid(peer.session, there) == original }

            val second = attach(desk, address, 80u, 24u)
            second.write("bye\r".encodeToByteArray())
            val ended =
                withTimeout(DEADLINE_MS) {
                    var event = second.receive()
                    while (event !is ChannelEvent.Closed) event = second.receive()
                    event
                }
            assertEquals(7, assertNotNull(ended.reason).exitCode)
        }

    @Test
    fun remoteViewerReturnsCreditBeyondTheInitialWindow() =
        withPair { _, desk, _ ->
            val program = """IFS= read -r line; head -c 400000 /dev/zero | tr '\000' x; echo all-done; exec cat"""
            val address = runProgram(desk, program, PEER)
            val viewer = attach(desk, address, 100u, 30u)
            viewer.write("go\r".encodeToByteArray())
            val output = viewer.readTextUntil("all-done")
            assertTrue(output.count { it == 'x' } > INITIAL_WINDOW, "expected more than one credit window of payload")
        }

    @Test
    fun remoteObserverGetsGridBeforePaintAcrossReconnect() =
        withPair { pair, desk, peer ->
            val address = runProgram(desk, "echo retained; exec cat", PEER)
            val leader = attach(peer.session, peerAddress(address), 12u, 24u)
            leader.readTextUntil("retained")
            val reply =
                TerminalAttachRpc.attach(
                    desk,
                    11u,
                    10u,
                    address,
                    observe = Optional.Value(true),
                    resizeNotifications = Optional.Value(true),
                )
            assertTrue(reply.resizeNotifications)
            val observer = assertNotNull(desk.stream(reply.channel))
            observer.expectGridThenPaint(12u, 24u)
            leader.resize(80u, 24u)
            observer.expectGridThenPaint(80u, 24u)

            pair.dropLine(desk, peer)
            observer.readTextUntil("[line to rohan lost; reconnecting...]")
            pair.withPeer { restarted ->
                val newLeader = attach(restarted, peerAddress(address), 90u, 30u)
                newLeader.readTextUntil("retained")
                pair.restoreLine()
                observer.expectGridThenPaint(90u, 30u)
                newLeader.resize(100u, 40u)
                observer.expectGridThenPaint(100u, 40u)
            }
        }

    @Test
    fun droppedMachineAndItsViewerRecoverOnTheSameSdkConnection() =
        withPair { pair, desk, peer ->
            val address = runProgram(desk, "echo ready; while IFS= read -r line; do echo got-\$line; done", PEER)
            val viewer = attach(desk, address, 100u, 30u)
            viewer.readTextUntil("ready")
            assertEquals(
                "connected",
                MachineListRpc
                    .list(desk)
                    .machines
                    .single()
                    .state,
            )

            pair.dropLine(desk, peer)
            val list = TerminalListRpc.list(desk)
            assertEquals("unreachable", list.machines.single().state)
            assertTrue(list.terminals.isEmpty())
            assertRpcKind("unavailable") { TerminalReadRpc.read(desk, address) }
            viewer.readTextUntil("[line to rohan lost; reconnecting...]")

            pair.restoreLine()
            eventually("machine connected again") {
                MachineListRpc
                    .list(desk)
                    .machines
                    .single()
                    .state == "connected"
            }
            assertEquals(listOf(address), addresses(desk))
            pair.withPeer { restarted ->
                eventually("the original viewer accepts input again") {
                    viewer.write("probe\r".encodeToByteArray())
                    "got-probe" in TerminalReadRpc.read(restarted, peerAddress(address)).text
                }
            }
            viewer.write("after\r".encodeToByteArray())
            viewer.readTextUntil("got-after")
        }

    @Test
    fun remoteWaitedRunReturnsOutputAndExitAfterLineLoss() =
        withPair { pair, desk, peer ->
            coroutineScope {
                val result =
                    async {
                        TerminalRunRpc.run(
                            desk,
                            on = OptionalNullable.Value(PEER),
                            argv = shell("echo started; IFS= read -r line; echo finished-fine; exit 3"),
                            wait = Optional.Value(true),
                            timeout = OptionalNullable.Value(30.0),
                        )
                    }
                eventually("waited program started on the peer") { addresses(peer.session) == listOf("t1") }
                pair.dropLine(desk, peer)
                pair.withPeer { restarted ->
                    attach(restarted, "t1", 80u, 24u).write("finish\r".encodeToByteArray())
                    eventually("waited program finished while offline") {
                        TerminalGetRpc.get(restarted, "t1").state == "finished"
                    }
                }
                pair.restoreLine()
                val run = result.await()
                assertEquals("$PEER/t1", run.address)
                assertTrue("finished-fine" in run.output.value())
                val wait: WaitResult = run.wait.value()
                assertEquals("exit", wait.reason)
                assertEquals(OptionalNullable.Value(3), wait.exitCode)
            }
        }

    @Test
    fun remoteDefaultShellAndShellLineStayOnThePeer() =
        withPair { pair, desk, _ ->
            val started = TerminalRunRpc.run(desk, on = OptionalNullable.Value(PEER))
            eventually("peer default shell starts") {
                "peer-own-shell" in TerminalReadRpc.read(desk, started.address).text
            }
            assertEquals(listOf(pair.peerShell.toString()), TerminalGetRpc.get(desk, started.address).argv)

            val line = "echo \$((6 * 7))"
            val waited =
                TerminalRunRpc.run(
                    desk,
                    on = OptionalNullable.Value(PEER),
                    line = OptionalNullable.Value(line),
                    wait = Optional.Value(true),
                )
            assertEquals("42", waited.output.value().trim())
            assertEquals(listOf("sh", "-c", line), waited.argv)
            assertRpcKind("invalid_params") {
                TerminalRunRpc
                    .run(
                        desk,
                        on = OptionalNullable.Value(PEER),
                        argv = Optional.Value(listOf("true")),
                        line = OptionalNullable.Value("true"),
                    )
            }
        }

    @Test
    fun parentWaitAndReverseSendUseTheRemoteChildAddress() =
        withPair { _, desk, peer ->
            val parent = runProgram(desk, "${status("idle")}; exec cat")
            val program = "${status("working")}; IFS= read -r line; ${status("idle")}; IFS= read -r line; exit 3"
            val child =
                TerminalRunRpc.run(
                    desk,
                    on = OptionalNullable.Value(PEER),
                    caller = OptionalNullable.Value(parent),
                    argv = shell(program),
                )
            assertEquals(OptionalNullable.Value(parent), child.parent)
            val there = peerAddress(child.address)
            val origin = ServerStatusRpc.status(desk).core.id
            val parentThere = TerminalGetRpc.get(peer.session, there).parent.value()
            assertEquals("$origin/$parent", parentThere)

            suspend fun waitForChildren(
                mode: Children,
                timeout: Double,
            ) = TerminalWaitRpc.wait(
                desk,
                caller = OptionalNullable.Value(parent),
                children = OptionalNullable.Value(mode),
                timeout = OptionalNullable.Value(timeout),
            )

            val working = waitForChildren(Children.All, 0.1)
            assertFalse(working.ended)
            assertEquals(child.address, working.children.single().terminal)

            val unrelated = runProgram(desk, "exec cat")
            assertRpcKind("denied") {
                TerminalSendRpc.send(
                    peer.session,
                    "$origin/$unrelated",
                    "refused",
                    caller = OptionalNullable.Value(there),
                )
            }
            TerminalSendRpc.send(peer.session, parentThere, "hi-parent", caller = OptionalNullable.Value(there))
            eventually("reverse send arrives with localized sender") {
                "<hc from=\"${child.address}\">hi-parent</hc>" in TerminalReadRpc.read(desk, parent).text
            }

            val viewer = attach(peer.session, there, 80u, 24u)
            viewer.write("next\r".encodeToByteArray())
            val idle = waitForChildren(Children.Any, 5.0)
            assertTrue(idle.ended)
            assertEquals(parent, idle.terminal)
            assertEquals(child.address, idle.children.single().terminal)
            val all = waitForChildren(Children.All, 5.0)
            assertTrue(all.ended)
            assertEquals(OptionalNullable.Value("idle"), all.children.single().status)
            viewer.write("end\r".encodeToByteArray())
            eventually("parent receives remote child's exit note") {
                val note = "<hc>${child.address} exited (exit 3). Read: hc read ${child.address}</hc>"
                note in TerminalReadRpc.read(desk, parent).text
            }
        }

    @Test
    fun remoteSendWithoutCallerPreservesPlainText() =
        withPair { _, desk, _ ->
            val program =
                """
                stty -echo; ${status("idle")}
                IFS= read -r line; printf 'got-[%s]\n' "${'$'}line"; exec cat
                """.trimIndent()
            val address = runProgram(desk, program, PEER)
            eventually("remote agent reported idle") {
                TerminalGetRpc.get(desk, address).reported == Optional.Value(true)
            }
            TerminalSendRpc.send(desk, address, "hello-plain")
            eventually("remote program read the plain line") {
                "got-[hello-plain]" in TerminalReadRpc.read(desk, address).text
            }
            assertFalse("<hc" in TerminalReadRpc.read(desk, address).text)
        }

    @Test
    fun negotiatedAutomaticInputSurvivesRemoteReattach() =
        withPair { pair, desk, peer ->
            val address =
                runProgram(
                    desk,
                    """
                    stty raw -echo
                    printf '|ready|\\r\\n'
                    for count in 1 10; do
                        hex=${'$'}(dd bs=1 count="${'$'}count" 2>/dev/null | od -An -tx1 | tr -d ' \\n')
                        printf '|hex:%s|\\r\\n' "${'$'}hex"
                    done
                    exec cat
                    """.trimIndent(),
                    PEER,
                )
            val attached = TerminalAttachRpc.attach(desk, 80u, 24u, address)
            assertTrue(attached.automaticInput)
            val viewer = assertNotNull(desk.stream(attached.channel))
            viewer.readTextUntil("|ready|")
            attach(peer.session, peerAddress(address), 100u, 30u)
            viewer.writeAutomaticInput(byteArrayOf(0x1b))
            viewer.readTextUntil("|hex:1b|")
            assertEquals(100u.toUShort() to 30u.toUShort(), grid(peer.session, peerAddress(address)))

            pair.dropLine(desk, peer)
            viewer.readTextUntil("[line to rohan lost; reconnecting...]")
            pair.withPeer { restarted ->
                val there = peerAddress(address)
                val leader = attach(restarted, there, 100u, 30u)
                leader.readTextUntil("|hex:1b|")
                pair.restoreLine()
                viewer.readTextUntil("|hex:1b|")
                eventually("the original viewer can resize after reattach") {
                    viewer.resize(81u, 25u)
                    grid(restarted, there) == (81u.toUShort() to 25u.toUShort())
                }
                leader.resize(100u, 30u)
                eventually("peer viewer takes back size control") {
                    grid(restarted, there) == (100u.toUShort() to 30u.toUShort())
                }
                viewer.writeAutomaticInput("[48;24;80t".encodeToByteArray())
                viewer.readTextUntil("|hex:5b34383b32343b383074|")
                assertEquals(100u.toUShort() to 30u.toUShort(), grid(restarted, there))
            }
        }

    private suspend fun attach(
        session: HerdrSession,
        address: String,
        cols: UShort,
        rows: UShort,
    ): ChannelStream = assertNotNull(session.stream(TerminalAttachRpc.attach(session, cols, rows, address).channel))

    private suspend fun ChannelStream.expectGridThenPaint(
        cols: UShort,
        rows: UShort,
    ) {
        val next = withTimeout(DEADLINE_MS) { receive() }
        val announced = assertIs<ChannelEvent.Resize>(next, "expected RESIZE before paint")
        assertEquals(cols to rows, announced.cols to announced.rows)
        readTextUntil("retained")
    }

    private suspend inline fun <reified T> EventSubscription.awaitEvent(crossinline matches: (T) -> Boolean): T =
        withTimeout(DEADLINE_MS) {
            var event = receive()
            while (event !is T || !matches(event)) event = receive()
            event
        }

    private fun withPair(test: suspend (CorePair, HerdrSession, PeerConnection) -> Unit) {
        PinnedCoreFixture.start().use { peer ->
            PinnedCoreFixture.start().use { desk ->
                val pair = CorePair(desk, peer)
                runBlocking {
                    withTimeout(45_000) {
                        pair.withPeerConnection { remote -> pair.withDesk { local -> test(pair, local, remote) } }
                    }
                }
            }
        }
    }

    private class PeerConnection(
        val session: HerdrSession,
        val transport: LocalProcessTransport,
    )

    private class CorePair(
        desk: PinnedCoreFixture,
        peer: PinnedCoreFixture,
    ) {
        val peerDirectory: Path = peer.scratch
        val peerShell: Path = peerDirectory.resolve("peer-shell")
        private val gate = desk.scratch.resolve("line-down")
        private val peerConfig = isolatedConfig(peer, shell = peerShell.toString())
        private val deskConfig = isolatedConfig(desk)
        private val bridge = desk.scratch.resolve("reach-peer")

        init {
            writeExecutable(
                peerShell,
                """
                #!/bin/sh
                echo peer-own-shell
                exec cat
                """.trimIndent(),
            )
            val environment =
                peerConfig.environment.entries.joinToString(" ") { (name, value) ->
                    "$name=${quote(value)}"
                }
            writeExecutable(
                bridge,
                """
                #!/bin/sh
                test ! -e ${quote(gate.toString())} || exit 1
                cd ${quote(peerDirectory.toString())} || exit 1
                exec /usr/bin/env -i $environment ${quote(peerConfig.executable)} connect
                """.trimIndent(),
            )
        }

        suspend fun withPeerConnection(body: suspend (PeerConnection) -> Unit) =
            withSession(peerConfig) { session, transport ->
                body(PeerConnection(session, transport))
            }

        suspend fun withPeer(body: suspend (HerdrSession) -> Unit) = withPeerConnection { body(it.session) }

        suspend fun withDesk(body: suspend (HerdrSession) -> Unit) =
            withSession(deskConfig) { desk, _ ->
                MachineAddRpc.add(
                    desk,
                    name = OptionalNullable.Value(PEER),
                    via = OptionalNullable.Value(bridge.toString()),
                )
                body(desk)
            }

        suspend fun restartPeer(peer: PeerConnection) {
            assertTrue(ServerRestartRpc.restart(peer.session).stopped)
            withTimeout(DEADLINE_MS) { peer.transport.awaitExit() }
            withPeer { ServerStatusRpc.status(it) }
        }

        suspend fun dropLine(
            desk: HerdrSession,
            peer: PeerConnection,
        ) {
            Files.createFile(gate)
            restartPeer(peer)
            eventually("gated machine unreachable") {
                MachineListRpc
                    .list(desk)
                    .machines
                    .single()
                    .state == "unreachable"
            }
        }

        fun restoreLine() {
            Files.delete(gate)
        }
    }

    private companion object {
        const val PEER = "rohan"
        const val INITIAL_WINDOW = 256 * 1024
        const val DEADLINE_MS = 10_000L

        fun isolatedConfig(
            core: PinnedCoreFixture,
            shell: String = "/bin/sh",
        ): LocalProcessConfig {
            val config = core.transportConfig()
            val environment =
                config.environment.filterKeys {
                    it in setOf("HOME", "HC_SESSION", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "PATH")
                }
            return LocalProcessConfig(
                config.executable,
                config.arguments,
                environment +
                    mapOf(
                        "SHELL" to shell,
                        "HC_RECONNECT_MS" to "200",
                        "HC_HEARTBEAT_MS" to "100",
                        "HC_QUIET_MS" to "0",
                        "HC_STARTED_MS" to "100",
                    ),
                core.scratch,
            )
        }

        suspend fun withSession(
            config: LocalProcessConfig,
            body: suspend (HerdrSession, LocalProcessTransport) -> Unit,
        ) {
            val transport = LocalProcessTransport.start(config)
            try {
                val session = HerdrSession.connect(transport, framed = true)
                try {
                    body(session, transport)
                } finally {
                    session.close()
                }
            } finally {
                transport.close()
            }
        }

        fun quote(text: String): String = "'${text.replace("'", "'\\''")}'"

        fun shell(program: String) = Optional.Value(listOf("/bin/sh", "-c", program))

        fun status(state: String) = """printf '\033]7501;state=$state\033\\'"""

        fun peerAddress(address: String): String = address.removePrefix("$PEER/")

        suspend fun runProgram(
            session: HerdrSession,
            program: String,
            on: String? = null,
        ): String =
            TerminalRunRpc
                .run(
                    session,
                    argv = shell(program),
                    on = on?.let { OptionalNullable.Value(it) } ?: OptionalNullable.Omitted,
                ).address

        suspend fun addresses(session: HerdrSession): List<String> {
            val list = TerminalListRpc.list(session)
            return list.terminals.map { it.address }
        }

        fun writeExecutable(
            path: Path,
            script: String,
        ) {
            Files.writeString(path, "$script\n")
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"))
        }

        suspend fun grid(
            session: HerdrSession,
            address: String,
        ): Pair<UShort, UShort> = TerminalGetRpc.get(session, address).let { it.cols to it.rows }

        suspend fun eventually(
            description: String,
            predicate: suspend () -> Boolean,
        ) {
            val reached =
                withTimeoutOrNull(DEADLINE_MS) {
                    while (!predicate()) delay(25)
                    true
                }
            assertEquals(true, reached, description)
        }

        suspend inline fun assertRpcKind(
            kind: String,
            call: () -> Unit,
        ) {
            val failure = assertFailsWith<RpcException> { call() }
            assertEquals(
                kind,
                failure.data
                    ?.jsonObject
                    ?.get("kind")
                    ?.jsonPrimitive
                    ?.content,
            )
        }

        fun <T> OptionalNullable<T>.value(): T = assertIs<OptionalNullable.Value<T>>(this).value

        fun <T> OptionalNullable<T>.valueOrNull(): T? = (this as? OptionalNullable.Value)?.value
    }
}
