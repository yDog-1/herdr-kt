package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.EventSubscription
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.FinishedEvent
import jp.ydog.herdr.kt.events.TerminalEventNotification
import jp.ydog.herdr.kt.events.TitleEvent
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerRestartRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStopRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalInterruptRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeysRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PinnedCoreOfficialM1ProofTest {
    @Test
    fun m1ChildDoesNotInheritTheCoreLaunchersSshConnection() =
        withCore(mapOf("SSH_CONNECTION" to "192.0.2.1 1234 192.0.2.2 22")) {
            withSession { session, _ ->
                val address = runShell(session, $$"""printf 'ssh=[%s]\n' "$SSH_CONNECTION" """)
                awaitExit(session, address)
                assertContains(TerminalReadRpc.read(session, address).text, "ssh=[]")
            }
        }

    @Test
    fun m1ListExposesTheFactsBehindCliWhatAndWhere() =
        withCore {
            withSession { session, _ ->
                val first = listOf("sleep", "45")
                val second = listOf("/bin/sh", "-c", "sleep 45")
                val place = mapOf("where" to "durable / main")
                val a =
                    TerminalRunRpc
                        .run(
                            session,
                            argv = Optional.Value(first),
                            labels = Optional.Value(place),
                            cwd = OptionalNullable.Value("/"),
                        ).address
                val b = TerminalRunRpc.run(session, argv = Optional.Value(second)).address
                val listed = TerminalListRpc.list(session).terminals.associateBy { it.address }
                assertEquals(setOf(a, b), listed.keys)
                val labelled = listed.getValue(a)
                assertEquals(first, labelled.argv)
                assertEquals("/", labelled.cwd)
                assertEquals(place, labelled.labels)
                assertEquals(second, listed.getValue(b).argv)
                assertEquals(emptyMap(), listed.getValue(b).labels)
            }
        }

    @Test
    fun m1FinishedEventPrecedesRetentionRemovalFromAllRecords() =
        withCore(mapOf("HC_RETAIN_MS" to "300")) {
            withSession { session, _ ->
                val events = Events.subscribe(session)
                val address = TerminalRunRpc.run(session, argv = Optional.Value(listOf("true"))).address
                val finished = events.awaitEvent<FinishedEvent>(address)
                assertEquals("exited", finished.reason)
                assertEquals(0, finished.exitCode)

                suspend fun listed() = TerminalListRpc.list(session, all = Optional.Value(true)).terminals

                withTimeout(8_000) {
                    while (listed().any { it.address == address }) delay(20)
                }
                assertRpcKind("not_found") { TerminalGetRpc.get(session, address) }
            }
        }

    @Test
    fun m1GetAndLabelReturnPublicFactsWithoutPrivateBookkeeping() =
        withCore {
            withSession { session, _ ->
                val address = runShell(session, "read -r line")
                val got = TerminalGetRpc.get(session, address)
                val labelled = TerminalLabelRpc.label(session, labels = mapOf("k" to "v"), terminal = address)
                val privateKeys = setOf("news", "seen", "scope", "holder", "printed")
                assertEquals(address, got.address)
                assertEquals(address, labelled.address)
                assertEquals("v", labelled.labels["k"])
                for (record in listOf(got, labelled)) {
                    assertEquals(emptySet(), record.additionalProperties.keys.intersect(privateKeys))
                }
            }
        }

    @Test
    fun m1ReadMarksDroppedHistoryForLiveAndFinishedTerminals() =
        withCore {
            withSession { session, _ ->
                val events = Events.subscribe(session)
                val address = runShell(session, "seq 1 20000; printf '\\033]2;history-ready\\007'; read -r line")
                assertEquals("history-ready", events.awaitEvent<TitleEvent>(address).title)
                val tail = TerminalReadRpc.read(session, address, lines = Optional.Value(10uL))
                assertTrue(tail.complete)
                assertTrue(tail.text.trimEnd().endsWith("\n20000"))
                val live = TerminalReadRpc.read(session, address, lines = Optional.Value(30_000uL))
                assertFalse(live.text.startsWith("1\n"))
                assertTrue(live.text.trimEnd().endsWith("\n20000"))
                assertFalse(live.complete)
                assertEquals("finished", TerminalKillRpc.kill(session, address).state)
                val finished = TerminalReadRpc.read(session, address, lines = Optional.Value(30_000uL))
                assertFalse(finished.complete)
                assertTrue(finished.text.trimEnd().endsWith("\n20000"))
            }
        }

    @Test
    fun m1FinishedProgramRetainsExitAndTextAndIsHiddenByDefault() =
        withCore {
            withSession { session, _ ->
                val argv = listOf("/bin/sh", "-c", "echo hello; exit 3")
                val address = TerminalRunRpc.run(session, argv = Optional.Value(argv)).address
                awaitExit(session, address)
                val done = TerminalGetRpc.get(session, address)
                assertEquals("finished", done.state)
                assertEquals(OptionalNullable.Value(3), done.exitCode)
                assertEquals(OptionalNullable.Value("exited"), done.reason)
                assertEquals(argv, done.argv)
                assertContains(TerminalReadRpc.read(session, address).text, "hello")
                val live = TerminalListRpc.list(session)
                assertEquals(emptyList(), live.terminals)
                assertEquals(1uL, live.hiddenFinished)
                val all = TerminalListRpc.list(session, all = Optional.Value(true)).terminals.single()
                assertEquals(address, all.address)
                assertEquals(OptionalNullable.Value(3), all.exitCode)
            }
        }

    @Test
    fun m1ChildGetsItsAddressCwdAndNormalizedTerminalIdentity() =
        withCore {
            withSession { original, _ ->
                val pid = ServerStatusRpc.status(original).pid
                withSession(launcherEnvironment = mapOf("FOO" to "bar", "TERM_PROGRAM" to "WezTerm")) { session, _ ->
                    assertEquals(pid, ServerStatusRpc.status(session).pid)
                    val cwd = Files.createDirectory(scratch.resolve("child")).toRealPath().toString()
                    val showEnvironment =
                        $$"""printf 'id=%s foo=%s tp=%s pwd=%s\n' "$HC_TERMINAL_ID" "$FOO" "$TERM_PROGRAM" "$PWD" """
                    val address =
                        TerminalRunRpc
                            .run(
                                session,
                                argv = Optional.Value(shell(showEnvironment)),
                                cwd = OptionalNullable.Value(cwd),
                            ).address
                    awaitExit(session, address)
                    assertContains(TerminalReadRpc.read(session, address).text, "id=$address foo= tp=ghostty pwd=$cwd")
                    val showIdentity = $$"""printf 'tp=%s v=%s.\n' "$TERM_PROGRAM" "$TERM_PROGRAM_VERSION" """
                    val callerIdentity = mapOf("TERM_PROGRAM" to "herdr", "TERM_PROGRAM_VERSION" to "0.9.3")
                    val normalized =
                        TerminalRunRpc
                            .run(
                                session,
                                argv = Optional.Value(shell(showIdentity)),
                                env = Optional.Value(callerIdentity),
                            ).address
                    awaitExit(session, normalized)
                    assertContains(TerminalReadRpc.read(session, normalized).text, "tp=ghostty v=1.3.2-dev.")
                    assertEquals(Optional.Value("ghostty 1.3.2-dev"), TerminalGetRpc.get(session, normalized).identity)
                }
            }
        }

    @Test
    fun m1SpawnFailureReturnsKindAndLeavesNoRecord() =
        withCore {
            withSession { session, _ ->
                assertRpcKind("spawn_failed") {
                    val missing = scratch.resolve("missing-program").toString()
                    TerminalRunRpc.run(session, argv = Optional.Value(listOf(missing)))
                }
                assertEquals(emptyList(), TerminalListRpc.list(session, all = Optional.Value(true)).terminals)
            }
        }

    @Test
    fun m1NamesAreValidatedAndCanBeReusedOnlyAfterExit() =
        withCore {
            withSession { session, _ ->
                val name = "worker"
                val first = runShell(session, "read -r line", name)
                assertRpcKind("name_taken") { runShell(session, "read -r line", name) }
                for (invalid in listOf("a/b", "t9", "")) {
                    assertRpcKind("invalid_params") { runShell(session, "exit 0", invalid) }
                }
                assertEquals(first, TerminalGetRpc.get(session, name).address)
                assertEquals("finished", TerminalKillRpc.kill(session, name).state)
                val second = runShell(session, "read -r line", name)
                assertNotEquals(first, second)
                assertEquals(second, TerminalGetRpc.get(session, name).address)
                assertEquals(OptionalNullable.Value(name), TerminalGetRpc.get(session, first).name)
            }
        }

    @Test
    fun m1LabelsUseIntersectionAndEmptyValuesRemoveLabels() =
        withCore {
            withSession { session, _ ->
                val role = "rex.role" to "reviewer"
                val pane = "herdr.pane" to "3"
                val terminal = runWithLabels(session, mapOf(role, "empty" to ""))
                assertEquals(mapOf(role), TerminalGetRpc.get(session, terminal).labels)
                val roleOnly = runWithLabels(session, mapOf(role))
                val paneOnly = runWithLabels(session, mapOf(pane))
                assertEquals(mapOf(role, pane), TerminalLabelRpc.label(session, mapOf(pane), terminal).labels)
                val both = mapOf(role, pane)

                suspend fun matching(labels: Map<String, String>): List<String> =
                    TerminalListRpc.list(session, labels = Optional.Value(labels)).terminals.map { it.address }

                assertEquals(listOf(terminal), matching(both))
                TerminalLabelRpc.label(session, mapOf(role.first to ""), terminal)
                assertEquals(mapOf(pane), TerminalGetRpc.get(session, terminal).labels)
                assertEquals(emptyList(), matching(both))
                assertEquals(listOf(roleOnly), matching(mapOf(role)))
                assertEquals(setOf(terminal, paneOnly), matching(mapOf(pane)).toSet())
            }
        }

    @Test
    fun m1KillReportsHangupAndEscalationSignals() =
        withCore {
            withSession(resetHangup = true) { session, _ ->
                val ordinary = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "45"))).address
                val hungUp = TerminalKillRpc.kill(session, ordinary)
                assertEquals("finished", hungUp.state)
                assertEquals(OptionalNullable.Value("killed"), hungUp.reason)
                assertEquals(OptionalNullable.Value(1), hungUp.signal)

                val events = Events.subscribe(session)
                val stubborn = runShell(session, "trap '' HUP TERM; printf '\\033]2;kill-ready\\007'; exec sleep 45")
                assertEquals("kill-ready", events.awaitEvent<TitleEvent>(stubborn).title)
                val escalated = TerminalKillRpc.kill(session, stubborn)
                assertEquals("finished", escalated.state)
                assertEquals(OptionalNullable.Value("killed"), escalated.reason)
                assertEquals(OptionalNullable.Value(9), escalated.signal)
            }
        }

    @Test
    fun m1RemoveRejectsLiveAndForgetsFinishedRecords() =
        withCore {
            withSession { session, _ ->
                val address = runShell(session, "read -r line")
                assertRpcKind("live") { TerminalRmRpc.rm(session, address) }
                assertEquals("live", TerminalGetRpc.get(session, address).state)
                assertEquals("finished", TerminalKillRpc.kill(session, address).state)
                assertEquals(address, TerminalRmRpc.rm(session, address).removed)
                assertRpcKind("not_found") { TerminalGetRpc.get(session, address) }
            }
        }

    @Test
    fun m1UnknownMachineAndKnownLocalMachineHaveDifferentErrorKinds() =
        withCore {
            withSession { session, _ ->
                val own = ServerStatusRpc.status(session).core.name
                val unknown = if (own == "absent-m1") "absent-m1-alt" else "absent-m1"
                assertRpcKind("machine_unknown") { TerminalGetRpc.get(session, "$unknown/t1") }
                assertRpcKind("not_found") { TerminalGetRpc.get(session, "$own/t1") }
            }
        }

    @Test
    fun m1PlannedRestartPreservesExactScreenAndProgram() =
        withCore(mapOf("HC_QUIET_MS" to "0")) {
            val (address, childPid, oldCorePid) =
                withSession { original, transport ->
                    val events = Events.subscribe(original)
                    val terminal =
                        runShell(
                            original,
                            """
                            stty -echo
                            printf 'one\ntwo\n\033]2;before\007'
                            read -r line
                            printf 'three\n\033]2;after\007'
                            read -r line
                            """.trimIndent(),
                        )
                    assertEquals("before", events.awaitEvent<TitleEvent>(terminal).title)
                    val child = TerminalGetRpc.get(original, terminal)
                    val childPid = assertIs<OptionalNullable.Value<UInt>>(child.pid).value
                    val corePid = ServerStatusRpc.status(original).pid
                    assertTrue(ServerRestartRpc.restart(original).stopped)
                    assertEquals(0, transport.awaitExit())
                    Triple(terminal, childPid, corePid)
                }
            withSession { replacement, _ ->
                assertNotEquals(oldCorePid, ServerStatusRpc.status(replacement).pid)
                val events = Events.subscribe(replacement, terminal = address)
                TerminalKeysRpc.keys(replacement, keys = listOf("enter"), terminal = address)
                assertEquals("after", events.awaitEvent<TitleEvent>(address).title)
                val adopted = TerminalGetRpc.get(replacement, address)
                assertEquals("live", adopted.state)
                assertEquals("exact", adopted.screen)
                assertEquals(OptionalNullable.Value(childPid), adopted.pid)
                val text = TerminalReadRpc.read(replacement, address).text
                assertContains(text, "one\ntwo\nthree")
                assertEquals(1, text.split("one").size - 1)
            }
        }

    @Test
    fun m1StopPreservesFinishedOutputAndDoesNotReuseAddresses() =
        withCore {
            val (done, live) =
                withSession { original, transport ->
                    val done = runShell(original, "echo bye")
                    awaitExit(original, done)
                    val live = runShell(original, "read -r line")
                    assertTrue(ServerStopRpc.stop(original).stopped)
                    assertEquals(0, transport.awaitExit())
                    done to live
                }
            withSession { replacement, _ ->
                assertContains(TerminalReadRpc.read(replacement, done).text, "bye")
                val stopped = TerminalGetRpc.get(replacement, live)
                assertEquals("finished", stopped.state)
                assertEquals(OptionalNullable.Value("server_stop"), stopped.reason)
                val next = TerminalRunRpc.run(replacement, argv = Optional.Value(listOf("true"))).address
                assertFalse(next in setOf(done, live))
            }
        }

    @Test
    fun m1RegistryWriteFailureDoesNotHideObservedCommandResults() =
        withCore(mapOf("HC_QUIET_MS" to "0")) {
            val sessionName = transportConfig().environment.getValue("HC_SESSION")
            val registry = scratch.resolve("state/herdr-core/$sessionName/terminals.json")
            withSession { session, transport ->
                val events = Events.subscribe(session)
                val address =
                    runShell(
                        session,
                        $$"""
                        trap '' INT
                        stty -echo
                        printf '\033]2;input-ready\007'
                        read -r first
                        read -r second
                        printf 'received:[%s][%s]\n\033]2;input-done\007' "$first" "$second"
                        read -r hold
                        """.trimIndent(),
                    )
                assertEquals("input-ready", events.awaitEvent<TitleEvent>(address).title)
                Files.delete(registry)
                Files.createDirectory(registry)
                try {
                    assertRpcKind("unavailable") { TerminalLabelRpc.label(session, mapOf("disk" to "failed"), address) }
                    assertEquals("failed", TerminalGetRpc.get(session, address).labels["disk"])
                    TerminalSendRpc.send(session, address, "written while saves fail")
                    TerminalKeysRpc.keys(session, listOf("enter"), address)
                    events.awaitEvent<TitleEvent>(address) { it.title == "input-done" }
                    assertContains(TerminalReadRpc.read(session, address).text, "received:[written while saves fail][]")
                    val timeout = OptionalNullable.Value(0.1)
                    val waited =
                        TerminalWaitRpc.wait(session, terminal = OptionalNullable.Value(address), timeout = timeout)
                    assertEquals("timeout", waited.reason)
                    assertFalse(waited.ended)
                    assertEquals("unknown", TerminalInterruptRpc.interrupt(session, address, timeout).outcome)
                } finally {
                    Files.delete(registry)
                }
                val restored = TerminalLabelRpc.label(session, mapOf("disk" to "restored"), address)
                assertEquals("restored", restored.labels["disk"])
                assertEquals("restored", TerminalGetRpc.get(session, address).labels["disk"])
                Files.delete(registry)
                Files.createDirectory(registry)
                try {
                    assertTrue(ServerStopRpc.stop(session).stopped)
                    assertEquals(0, transport.awaitExit())
                } finally {
                    Files.delete(registry)
                }
            }
            withSession { fresh, _ ->
                assertEquals(emptyList(), TerminalListRpc.list(fresh).terminals)
            }
        }

    @Test
    fun m1OscTitleIsPublicThroughEventsAndGet() =
        withCore {
            withSession { session, _ ->
                val events = Events.subscribe(session)
                val script = $$"""for i in 1 2 3 4 5 6 7 8 9; do printf '\033]2;spin %s\007' "$i"; done; read -r line"""
                val address = runShell(session, script)
                events.awaitEvent<TitleEvent>(address) { it.title == "spin 9" }
                assertEquals(Optional.Value("spin 9"), TerminalGetRpc.get(session, address).title)
            }
        }

    private fun shell(script: String): List<String> = listOf("/bin/sh", "-c", script)

    private suspend fun runShell(
        session: HerdrSession,
        script: String,
        name: String? = null,
    ): String =
        TerminalRunRpc
            .run(
                session,
                argv = Optional.Value(shell(script)),
                name = if (name == null) OptionalNullable.Omitted else OptionalNullable.Value(name),
            ).address

    private suspend fun runWithLabels(
        session: HerdrSession,
        labels: Map<String, String>,
    ): String =
        TerminalRunRpc
            .run(
                session,
                argv = Optional.Value(shell("read -r line")),
                labels = Optional.Value(labels),
            ).address

    private suspend fun awaitExit(
        session: HerdrSession,
        address: String,
    ) {
        val stopped =
            TerminalWaitRpc.wait(
                session,
                terminal = OptionalNullable.Value(address),
                timeout = OptionalNullable.Value(8.0),
            )
        assertTrue(stopped.ended)
        assertEquals("exit", stopped.reason)
    }

    private suspend inline fun <reified T : TerminalEventNotification> EventSubscription.awaitEvent(
        address: String,
        crossinline accept: (T) -> Boolean = { true },
    ): T =
        withTimeout(8_000) {
            var event = receive()
            while (event !is T || event.terminal != address || !accept(event)) {
                event = receive()
            }
            event
        }

    private suspend fun assertRpcKind(
        expected: String,
        call: suspend () -> Unit,
    ) {
        val error = assertFailsWith<RpcException> { call() }
        val kind = error.data?.jsonObject?.get("kind")
        assertEquals(expected, kind?.jsonPrimitive?.content, error.message)
    }

    private fun withCore(
        extraEnvironment: Map<String, String> = emptyMap(),
        test: suspend PinnedCoreFixture.() -> Unit,
    ) {
        PinnedCoreFixture.start(extraEnvironment).use { core ->
            runBlocking { withTimeout(40_000) { core.test() } }
        }
    }

    private suspend fun <T> PinnedCoreFixture.withSession(
        launcherEnvironment: Map<String, String> = emptyMap(),
        resetHangup: Boolean = false,
        test: suspend (HerdrSession, LocalProcessTransport) -> T,
    ): T {
        val fixture = transportConfig()
        val allowed = setOf("PATH", "HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "SSH_CONNECTION")
        val environment = fixture.environment.filterKeys { it.startsWith("HC_") || it in allowed } + launcherEnvironment
        val executable = if (resetHangup) "env" else fixture.executable
        val arguments =
            if (resetHangup) {
                listOf("--default-signal=HUP", fixture.executable) + fixture.arguments
            } else {
                fixture.arguments
            }
        val config = LocalProcessConfig(executable, arguments, environment, workingDirectory = scratch)
        val transport = LocalProcessTransport.start(config)
        val session = HerdrSession.connect(transport, framed = true)
        return try {
            test(session, transport)
        } finally {
            session.close()
        }
    }
}
