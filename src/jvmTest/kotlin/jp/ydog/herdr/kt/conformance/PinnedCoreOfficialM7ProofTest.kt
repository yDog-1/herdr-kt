package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Children
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerRestartRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TemplatesRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalInterruptRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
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
import kotlin.test.assertTrue

@Suppress("StringShouldBeRawString")
class PinnedCoreOfficialM7ProofTest {
    @Test
    fun templateBodyPromptAndFreshConfiguration() =
        withCore { core, session ->
            val command =
                "sh -c 'printf \"\\033]7501;state=idle\\033\\\\\"; stty -echo; " +
                    "while read -r l; do printf \"\\033]7501;state=working\\033\\\\\"; " +
                    "echo got:\$l; printf \"\\033]7501;state=done\\033\\\\\"; done'"
            template(core, "reviewer", "description: first\ncommand: $command", "You review code.\nBe brief.\n")
            val first = TerminalRunRpc.run(session, argv = Optional.Value(listOf("reviewer", "review x")))
            assertEquals(OptionalNullable.Value("reviewer"), first.template)
            assertTrue((first.firstMessage as OptionalNullable.Value).value.sent)
            assertEquals(OptionalNullable.Value(true), first.firstMessage.value.started)
            assertEquals(OptionalNullable.Value("reviewer"), TerminalGetRpc.get(session, first.address).template)
            val output = awaitText(session, first.address, "got:review x")
            assertContains(output, "got:You review code.")
            assertContains(output, "got:Be brief.")
            assertEquals(
                "reviewer",
                TemplatesRpc
                    .list(session)
                    .templates
                    .single()
                    .name,
            )
            assertEquals(
                "first",
                TemplatesRpc
                    .list(session)
                    .templates
                    .single()
                    .description,
            )
            template(core, "reviewer", "description: second\ncommand: $command", "New body.\n")
            val second = TerminalRunRpc.run(session, argv = Optional.Value(listOf("reviewer", "new task")))
            assertTrue((second.firstMessage as OptionalNullable.Value).value.sent)
            assertContains(awaitText(session, second.address, "got:new task"), "got:New body.")
            assertEquals(
                "second",
                TemplatesRpc
                    .list(session)
                    .templates
                    .single()
                    .description,
            )
            val plain = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", "echo plain")))
            assertTrue(plain.template !is OptionalNullable.Value)
            assertContains(awaitText(session, plain.address, "plain"), "plain")
        }

    @Test
    fun startupDoneDoesNotCompleteDeliveredTask() =
        withCore { core, session ->
            for (mode in listOf(Children.All, Children.Any)) {
                val gate = core.scratch.resolve("finish-$mode")
                val report = core.scratch.resolve("report-$mode")
                val command =
                    "sh -c 'stty -echo; printf \"\\033]7501;state=done\\033\\\\\"; read -r task; " +
                        "while [ ! -f \"$report\" ]; do sleep 0.01; done; " +
                        "printf \"\\033]7501;state=done:id=sub\\033\\\\\"; " +
                        "while [ ! -f \"$gate\" ]; do sleep 0.01; done; " +
                        "printf \"\\033]7501;state=done\\033\\\\\"; read -r x'"
                template(core, "worker", "command: $command", "")
                val parent = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", "read -r x"))).address
                val child =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("worker", "task")),
                        parent = OptionalNullable.Value(parent),
                    )
                assertTrue((child.firstMessage as OptionalNullable.Value).value.sent)

                suspend fun wait(seconds: Double) =
                    TerminalWaitRpc
                        .wait(
                            session,
                            terminal = OptionalNullable.Value(parent),
                            children = OptionalNullable.Value(mode),
                            timeout = OptionalNullable.Value(seconds),
                        )
                val beforeReport = wait(0.1)
                assertEquals("timeout", beforeReport.reason)
                assertFalse(beforeReport.children.single().ended)
                Files.writeString(report, "")
                withTimeout(8_000) {
                    while (true) {
                        val records = TerminalGetRpc.get(session, child.address).records
                        if ((records as? Optional.Value)?.value?.get("sub")?.state == "done") break
                        delay(20)
                    }
                }
                val pending = wait(0.1)
                assertEquals("timeout", pending.reason)
                assertFalse(pending.children.single().ended)
                Files.writeString(gate, "")
                val done = wait(5.0)
                assertEquals("children", done.reason)
                assertTrue(done.children.single().ended)
                assertEquals(OptionalNullable.Value("done"), done.children.single().status)
            }
        }

    @Test
    fun unreportedAgentDoesNotReceiveFirstMessageButQuietAgentDoes() =
        withCore { core, session ->
            template(core, "mute", "command: sh -c 'stty -echo; echo dialog; read -r l; echo got:\$l'", "hello\n")
            val mute = TerminalRunRpc.run(session, argv = Optional.Value(listOf("mute", "go")))
            val first = (mute.firstMessage as OptionalNullable.Value).value
            assertFalse(first.sent)
            assertContains((first.reason as OptionalNullable.Value).value, "never reported")
            assertContains(awaitText(session, mute.address, "dialog"), "dialog")
            assertFalse(TerminalReadRpc.read(session, mute.address).text.contains("got:"))
            assertEquals("live", TerminalGetRpc.get(session, mute.address).state)
            template(
                core,
                "quiet",
                "ready: quiet\ncommand: sh -c 'stty -echo; echo banner; while read -r l; do echo got:\$l; done'",
                "hello\n",
            )
            val quiet = TerminalRunRpc.run(session, argv = Optional.Value(listOf("quiet", "go")))
            assertTrue((quiet.firstMessage as OptionalNullable.Value).value.sent)
            assertContains(awaitText(session, quiet.address, "got:go"), "got:hello")
            template(core, "broken", "command: sh -c 'exit 3'", "hello\n")
            val broken =
                TerminalRunRpc.run(session, argv = Optional.Value(listOf("broken", "go")), rm = Optional.Value(true))
            val brokenMessage = (broken.firstMessage as OptionalNullable.Value).value
            assertFalse(brokenMessage.sent)
            assertContains((brokenMessage.reason as OptionalNullable.Value).value, "exited")
            template(
                core,
                "noisy",
                "ready: quiet\ncommand: sh -c 'while :; do echo tick; sleep 0.1; done'",
                "hello\n",
            )
            val noisy = TerminalRunRpc.run(session, argv = Optional.Value(listOf("noisy", "go")))
            assertFalse((noisy.firstMessage as OptionalNullable.Value).value.sent)
            assertContains(awaitText(session, noisy.address, "tick"), "tick")
        }

    @Test
    fun completionWithinStartedWindowSurvivesIdle() =
        withCore(startedMs = "1000") { core, session ->
            for (mode in listOf(Children.All, Children.Any)) {
                val command =
                    "sh -c 'stty -echo; printf \"\\033]7501;state=idle\\033\\\\\"; read -r task; " +
                        "printf \"\\033]7501;state=done\\033\\\\\"; " +
                        "printf \"\\033]7501;state=idle\\033\\\\\"; read -r x'"
                template(core, "worker", "command: $command", "")
                val parent = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", "read -r x"))).address
                val child =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("worker", "task")),
                        parent = OptionalNullable.Value(parent),
                    )
                assertTrue((child.firstMessage as OptionalNullable.Value).value.sent)
                val result = waitChildren(session, parent, mode, 0.1)
                assertEquals("children", result.reason, "mode=$mode child=$child result=$result")
                assertTrue(result.children.single().ended)
            }
        }

    @Test
    fun startupIdleAndWorkingDoNotCompleteFirstTask() =
        withCore { core, session ->
            for (mode in listOf(Children.All, Children.Any)) {
                val start = core.scratch.resolve("start-$mode")
                val finish = core.scratch.resolve("finish-$mode")
                val command =
                    "sh -c 'stty -echo; printf \"\\033]7501;state=idle\\033\\\\\"; read -r task; " +
                        "while [ ! -f \"$start\" ]; do sleep 0.01; done; " +
                        "printf \"\\033]7501;state=working\\033\\\\\"; " +
                        "while [ ! -f \"$finish\" ]; do sleep 0.01; done; " +
                        "printf \"\\033]7501;state=idle\\033\\\\\"; read -r x'"
                template(core, "worker", "command: $command", "")
                val parent = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", "read -r x"))).address
                val child =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("worker", "task")),
                        parent = OptionalNullable.Value(parent),
                    )
                val first = (child.firstMessage as OptionalNullable.Value).value
                assertTrue(first.sent)
                assertEquals(OptionalNullable.Value(false), first.started)
                val pending = waitChildren(session, parent, mode, 0.1)
                assertEquals("timeout", pending.reason)
                assertFalse(pending.children.single().ended)
                Files.writeString(start, "")
                withTimeout(8_000) {
                    while (true) {
                        val status = TerminalGetRpc.get(session, child.address).status as? OptionalNullable.Value
                        if (status?.value?.state == "working") break
                        delay(20)
                    }
                }
                assertEquals("timeout", waitChildren(session, parent, mode, 0.1).reason)
                Files.writeString(finish, "")
                val done = waitChildren(session, parent, mode, 5.0)
                assertEquals("children", done.reason)
                assertTrue(done.children.single().ended)
                assertEquals(1uL, done.children.single().turn)
                assertEquals(OptionalNullable.Value("idle"), done.children.single().status)
            }
        }

    @Test
    fun templatesReloadCommandsAndPreserveShellAssignments() =
        withCore { core, session ->
            template(core, "echo", "description: one\ncommand: V=first-version sh -c 'echo got-\$V; read -r x'", "")
            val first = TerminalRunRpc.run(session, argv = Optional.Value(listOf("echo")))
            template(core, "echo", "description: two\ncommand: sh -c 'echo second-version; read -r x'", "")
            val second = TerminalRunRpc.run(session, argv = Optional.Value(listOf("echo")))
            assertContains(awaitText(session, first.address, "got-first-version"), "got-first-version")
            assertContains(awaitText(session, second.address, "second-version"), "second-version")
            assertEquals(
                "two",
                TemplatesRpc
                    .list(session)
                    .templates
                    .single()
                    .description,
            )
            val plain = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", "echo plain")))
            assertTrue(plain.template !is OptionalNullable.Value)
            assertContains(awaitText(session, plain.address, "plain"), "plain")
        }

    @Test
    fun callerIsIncludedInWorkerFirstMessage() =
        withCore { core, session ->
            val command =
                "sh -c 'printf \"\\033]7501;state=idle\\033\\\\\"; stty -echo; " +
                    "while read -r l; do echo got:\$l; done'"
            template(core, "reviewer", "command: $command", "You review code.\n")
            val boss =
                TerminalRunRpc
                    .run(
                        session,
                        argv = Optional.Value(listOf("sh", "-c", "printf '\\033]7501;state=idle\\033\\\\'; read -r x")),
                        name = OptionalNullable.Value("boss"),
                    ).address
            withTimeout(8_000) {
                while (TerminalGetRpc.get(session, boss).reported != Optional.Value(true)) delay(20)
            }
            val child =
                TerminalRunRpc.run(
                    session,
                    argv = Optional.Value(listOf("reviewer", "review x")),
                    caller = OptionalNullable.Value(boss),
                )
            assertTrue((child.firstMessage as OptionalNullable.Value).value.sent)
            val text = awaitText(session, child.address, "got:review x</hc>")
            val opening = "got:<hc from=\"$boss boss\" reach=\"hc send $boss when done or stuck\">"
            assertContains(text, opening + "You review code.")
        }

    @Test
    fun templateSubmitAndInterruptUseConfiguredKeys() =
        withCore { core, session ->
            val command =
                "printf '\\033]7501;state=idle\\033\\\\'; " +
                    "stty raw -echo; while :; do dd bs=1 count=1 2>/dev/null | od -An -tx1; done"
            template(core, "tabby", "submit: tab\nstop: ctrl+g\npaste_gap_ms: 50\ncommand: $command", "")
            val result = TerminalRunRpc.run(session, argv = Optional.Value(listOf("tabby", "x")))
            assertTrue((result.firstMessage as OptionalNullable.Value).value.sent)
            assertContains(awaitText(session, result.address, "78"), "78")
            withTimeout(8_000) {
                while (!TerminalReadRpc
                        .read(session, result.address)
                        .text
                        .split(Regex("\\s+"))
                        .filter { it.isNotBlank() }
                        .takeLast(2)
                        .equals(listOf("78", "09"))
                ) {
                    delay(20)
                }
            }
            TerminalInterruptRpc.interrupt(session, terminal = result.address, timeout = OptionalNullable.Value(1.0))
            withTimeout(8_000) {
                while (TerminalReadRpc
                        .read(session, result.address)
                        .text
                        .split(Regex("\\s+"))
                        .filter { it.isNotBlank() }
                        .lastOrNull() != "07"
                ) {
                    delay(20)
                }
            }
            val failure =
                assertFailsWith<RpcException> {
                    TerminalRunRpc.run(session, argv = Optional.Value(listOf("nosuch-template-or-program-m7")))
                }
            assertEquals(
                "spawn_failed",
                failure.data
                    ?.jsonObject
                    ?.get("kind")
                    ?.jsonPrimitive
                    ?.content,
            )
            assertEquals(
                "tabby",
                TemplatesRpc
                    .list(session)
                    .templates
                    .single()
                    .name,
            )
        }

    @Test
    fun startupDoneRemainsPendingAfterRestartOrCrash() {
        for (crash in listOf(false, true)) {
            for (mode in listOf(Children.All, Children.Any)) {
                withRecoverableCore { core, original ->
                    val gate = core.scratch.resolve("finish")
                    val report = core.scratch.resolve("report")
                    val command =
                        "sh -c 'stty -echo; printf \"\\033]7501;state=done\\033\\\\\"; read -r task; " +
                            "while [ ! -f \"$report\" ]; do sleep 0.01; done; " +
                            "printf \"\\033]7501;state=done:id=sub\\033\\\\\"; " +
                            "while [ ! -f \"$gate\" ]; do sleep 0.01; done; " +
                            "printf \"\\033]7501;state=done\\033\\\\\"; read -r x'"
                    template(core, "worker", "command: $command", "")
                    val parent =
                        TerminalRunRpc.run(original, argv = Optional.Value(listOf("sh", "-c", "read -r x"))).address
                    val child =
                        TerminalRunRpc.run(
                            original,
                            argv = Optional.Value(listOf("worker", "task")),
                            parent = OptionalNullable.Value(parent),
                        )
                    assertTrue((child.firstMessage as OptionalNullable.Value).value.sent)
                    replaceCore(core, original, crash).useSession { resumed ->
                        val pending = waitChildren(resumed, parent, mode, 0.1)
                        assertEquals("timeout", pending.reason)
                        assertFalse(pending.children.single().ended)
                        Files.writeString(report, "")
                        withTimeout(8_000) {
                            while (true) {
                                val records = TerminalGetRpc.get(resumed, child.address).records as? Optional.Value
                                if (records?.value?.get("sub")?.state == "done") break
                                delay(20)
                            }
                        }
                        assertEquals("timeout", waitChildren(resumed, parent, mode, 0.1).reason)
                        Files.writeString(gate, "")
                        val done = waitChildren(resumed, parent, mode, 5.0)
                        assertEquals("children", done.reason)
                        assertTrue(done.children.single().ended)
                    }
                }
            }
        }
    }

    @Test
    fun firstTaskFinishesWithoutWorkingReport() {
        for (mode in listOf(Children.All, Children.Any)) {
            for (state in listOf("done", "blocked", "error", "exit")) {
                withCore { core, session ->
                    val gate = core.scratch.resolve("finish")
                    val end =
                        if (state == "exit") "exit 7" else "printf \"\\033]7501;state=$state\\033\\\\\"; read -r x"
                    val command =
                        "sh -c 'stty -echo; printf \"\\033]7501;state=idle\\033\\\\\"; read -r task; " +
                            "while [ ! -f \"$gate\" ]; do sleep 0.01; done; $end'"
                    template(core, "worker", "command: $command", "")
                    val parent =
                        TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", "read -r x"))).address
                    val child =
                        TerminalRunRpc.run(
                            session,
                            argv = Optional.Value(listOf("worker", "first task")),
                            parent = OptionalNullable.Value(parent),
                        )
                    assertTrue((child.firstMessage as OptionalNullable.Value).value.sent)
                    Files.writeString(gate, "")
                    val result = waitChildren(session, parent, mode, 5.0)
                    assertEquals("children", result.reason, "$mode $state")
                    val ended = result.children.single()
                    assertTrue(ended.ended)
                    if (state == "exit") {
                        assertEquals(OptionalNullable.Value(7), ended.exitCode)
                    } else {
                        assertEquals(OptionalNullable.Value(state), ended.status)
                    }
                }
            }
        }
    }

    @Test
    fun completedTaskIsReconciledAfterCrash() {
        for (mode in listOf(Children.All, Children.Any)) {
            withRecoverableCore { core, original ->
                val gate = core.scratch.resolve("finish")
                val finished = core.scratch.resolve("finished")
                val command =
                    "sh -c 'stty -echo; printf \"\\033]7501;state=idle\\033\\\\\"; read -r task; " +
                        "while [ ! -f \"$gate\" ]; do sleep 0.01; done; " +
                        "printf \"\\033]7501;state=done\\033\\\\\"; touch \"$finished\"; read -r x'"
                template(core, "worker", "command: $command", "")
                val parent =
                    TerminalRunRpc.run(original, argv = Optional.Value(listOf("sh", "-c", "read -r x"))).address
                val child =
                    TerminalRunRpc.run(
                        original,
                        argv = Optional.Value(listOf("worker", "task")),
                        parent = OptionalNullable.Value(parent),
                    )
                assertTrue((child.firstMessage as OptionalNullable.Value).value.sent)
                killCore(original)
                Files.writeString(gate, "")
                withTimeout(8_000) { while (!Files.exists(finished)) delay(20) }
                val transport = LocalProcessTransport.start(core.transportConfig())
                HerdrSession.connect(transport, framed = true).useSession { resumed ->
                    val done = waitChildren(resumed, parent, mode, 0.1)
                    assertEquals("children", done.reason)
                    assertTrue(done.children.single().ended)
                    if (mode == Children.Any) {
                        replaceCore(core, resumed, false).useSession { restarted ->
                            assertEquals("timeout", waitChildren(restarted, parent, mode, 0.1).reason)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun doneThenIdleDuringGracefulHandoverIsRetained() {
        for (mode in listOf(Children.All, Children.Any)) {
            withRecoverableCore { core, original ->
                val gate = core.scratch.resolve("finish")
                val finished = core.scratch.resolve("finished")
                val command =
                    "sh -c 'stty -echo; printf \"\\033]7501;state=idle\\033\\\\\"; read -r task; " +
                        "while [ ! -f \"$gate\" ]; do sleep 0.01; done; " +
                        "printf \"\\033]7501;state=done\\033\\\\\"; " +
                        "printf \"\\033]7501;state=idle\\033\\\\\"; touch \"$finished\"; read -r x'"
                template(core, "worker", "command: $command", "")
                val parent =
                    TerminalRunRpc.run(original, argv = Optional.Value(listOf("sh", "-c", "read -r x"))).address
                val child =
                    TerminalRunRpc.run(
                        original,
                        argv = Optional.Value(listOf("worker", "first task")),
                        parent = OptionalNullable.Value(parent),
                    )
                assertTrue((child.firstMessage as OptionalNullable.Value).value.sent)
                val process = ProcessHandle.of(ServerStatusRpc.status(original).pid.toLong()).orElseThrow()
                check(process.destroy())
                withTimeout(8_000) { while (process.isAlive) delay(20) }
                Files.writeString(gate, "")
                withTimeout(8_000) { while (!Files.exists(finished)) delay(20) }
                val transport = LocalProcessTransport.start(core.transportConfig())
                HerdrSession.connect(transport, framed = true).useSession { resumed ->
                    val result = waitChildren(resumed, parent, mode, 0.1)
                    assertEquals("children", result.reason)
                    assertTrue(result.children.single().ended)
                    assertEquals(OptionalNullable.Value("idle"), result.children.single().status)
                    assertEquals("exact", TerminalGetRpc.get(resumed, child.address).screen)
                }
            }
        }
    }

    @Test
    fun typedRunOptionsAndProgramArgumentsRemainDistinct() =
        withCore { core, session ->
            val command =
                "sh -c 'printf \"\\033]7501;state=idle\\033\\\\\"; stty -echo; " +
                    "while read -r l; do echo got:\$l; done'"
            template(core, "reviewer", "description: r\ncommand: $command", "")
            val cwd = core.scratch.toString()
            val result =
                TerminalRunRpc.run(
                    session,
                    argv = Optional.Value(listOf("reviewer", "review x")),
                    cwd = OptionalNullable.Value(cwd),
                    name = OptionalNullable.Value("r1"),
                    labels = Optional.Value(mapOf("k" to "v")),
                    noNotify = Optional.Value(true),
                )
            assertEquals(OptionalNullable.Value("r1"), result.name)
            assertTrue((result.firstMessage as OptionalNullable.Value).value.sent)
            val got = TerminalGetRpc.get(session, "r1")
            assertEquals("v", got.labels["k"])
            assertEquals(Optional.Value(false), got.notify)
            assertEquals(cwd, got.cwd)
            val text = awaitText(session, result.address, "got:review x")
            assertFalse(text.contains("--name"))
            val program =
                TerminalRunRpc.run(
                    session,
                    argv = Optional.Value(listOf("sh", "-c", "echo args:\$*; read -r x", "sh", "--name", "x")),
                )
            assertContains(awaitText(session, program.address, "args:--name x"), "args:--name x")
        }

    private fun withRecoverableCore(test: suspend (PinnedCoreFixture, HerdrSession) -> Unit) {
        val env = mapOf("HC_QUIET_MS" to "0", "HC_STARTED_MS" to "100", "HC_HOLDER_GRACE_MS" to "60000")
        PinnedCoreFixture.start(env).use { core ->
            runBlocking {
                withTimeout(50_000) {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    HerdrSession.connect(transport, framed = true).useSession { session ->
                        test(core, session)
                    }
                }
            }
        }
    }

    private suspend fun HerdrSession.useSession(block: suspend (HerdrSession) -> Unit) {
        try {
            block(this)
        } finally {
            close()
        }
    }

    private suspend fun killCore(session: HerdrSession) {
        val pid = ServerStatusRpc.status(session).pid.toLong()
        val process = ProcessHandle.of(pid).orElseThrow()
        check(process.destroyForcibly())
        withTimeout(8_000) { while (process.isAlive) delay(20) }
    }

    private suspend fun replaceCore(
        core: PinnedCoreFixture,
        session: HerdrSession,
        crash: Boolean,
    ): HerdrSession {
        if (crash) {
            killCore(session)
        } else {
            val process = ProcessHandle.of(ServerStatusRpc.status(session).pid.toLong()).orElseThrow()
            assertTrue(ServerRestartRpc.restart(session).stopped)
            withTimeout(8_000) { while (process.isAlive) delay(20) }
        }
        return HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
    }

    private suspend fun waitChildren(
        session: HerdrSession,
        parent: String,
        mode: Children,
        seconds: Double,
    ) = TerminalWaitRpc.wait(
        session,
        caller = OptionalNullable.Value(parent),
        terminal = OptionalNullable.Value(parent),
        children = OptionalNullable.Value(mode),
        timeout = OptionalNullable.Value(seconds),
    )

    private fun template(
        core: PinnedCoreFixture,
        name: String,
        header: String,
        body: String,
    ) {
        val directory = Files.createDirectories(core.scratch.resolve("config/herdr-core/templates"))
        Files.writeString(directory.resolve("$name.md"), "---\n$header\n---\n$body")
    }

    private suspend fun awaitText(
        session: HerdrSession,
        terminal: String,
        text: String,
    ): String =
        withTimeout(8_000) {
            while (true) {
                val output = TerminalReadRpc.read(session, terminal).text
                if (output.contains(text)) return@withTimeout output
                delay(20)
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }

    private fun withCore(
        startedMs: String = "100",
        test: suspend (PinnedCoreFixture, HerdrSession) -> Unit,
    ) {
        val environment = mapOf("HC_QUIET_MS" to "0", "HC_STARTED_MS" to startedMs, "HC_READY_MS" to "1500")
        PinnedCoreFixture.start(environment).use { core ->
            runBlocking {
                withTimeout(40_000) {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val session = HerdrSession.connect(transport, framed = true)
                    try {
                        test(core, session)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }
}
