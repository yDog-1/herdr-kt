package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Children
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

@Suppress("LargeClass")
class PinnedCoreOfficialM6ProofTest {
    @Test
    fun parentSelectionAndMissingParent() =
        scenario { session, _ ->
            val outside = run(session, "exec sleep 100")
            assertEquals(OptionalNullable.Null, outside.parent)
            val parent = outside.address
            val child = TerminalRunRpc.run(session, argv = shell("exec sleep 100"), caller = value(parent))
            assertEquals(value(parent), child.parent)
            val orphan =
                TerminalRunRpc.run(
                    session,
                    argv = shell("exec sleep 100"),
                    caller = value(parent),
                    noParent = Optional.Value(true),
                )
            assertEquals(OptionalNullable.Null, orphan.parent)
            val adopted = TerminalRunRpc.run(session, argv = shell("exec sleep 100"), parent = value(parent))
            assertEquals(value(parent), adopted.parent)
            val error =
                assertFailsWith<RpcException> {
                    TerminalRunRpc.run(session, argv = shell("true"), parent = value("t99999"))
                }
            assertEquals(
                "not_found",
                error.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
        }

    @Test
    fun childrenFollowParentUnlessOutliving() =
        scenario { session, _ ->
            val parent = run(session, "exec sleep 100").address
            val child = TerminalRunRpc.run(session, argv = shell("exec sleep 100"), parent = value(parent)).address
            val survivor =
                TerminalRunRpc
                    .run(
                        session,
                        argv = shell("exec sleep 100"),
                        parent = value(parent),
                        outliveParent = Optional.Value(true),
                    ).address
            TerminalKillRpc.kill(session, parent)
            eventually { TerminalGetRpc.get(session, child).state == "finished" }
            assertEquals("live", TerminalGetRpc.get(session, survivor).state)
        }

    @Test
    fun childrenWaitReportsIdleAndWorkingAndUnseenNews() =
        scenario { session, core ->
            val parent = run(session, "exec sleep 100").address
            val idle = child(session, parent, "r state=idle; exec sleep 100", core)
            val working = child(session, parent, "r state=working; w go; r state=done; exec sleep 100", core)
            state(session, idle, "idle")
            state(session, working, "working")
            val allPending =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.All),
                    timeout = value(0.2),
                )
            assertFalse(allPending.ended)
            assertEquals(setOf(idle, working), allPending.children.map { it.terminal }.toSet())
            core.touch("go")
            state(session, working, "done")
            val news =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.Any),
                    timeout = value(5.0),
                )
            assertEquals(listOf(working), news.children.filter { it.ended }.map { it.terminal })
            val all =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.All),
                    timeout = value(5.0),
                )
            assertTrue(all.ended)
            assertEquals(
                setOf(idle, working),
                all.children
                    .filter { it.ended }
                    .map { it.terminal }
                    .toSet(),
            )
            val noNews =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.Any),
                    timeout = value(0.2),
                )
            assertEquals("timeout", noNews.reason)
        }

    @Test
    fun agentMessagesIdentifyCallerAndPersonMessagesStayPlain() =
        scenario { session, _ ->
            val sender =
                TerminalRunRpc
                    .run(
                        session,
                        argv = shell(reportHelper + "r state=idle; exec sleep 100"),
                        name = value("boss"),
                    ).address
            val receiver =
                run(
                    session,
                    reportHelper + "stty -echo; r state=idle; while read -r l; do echo got:\"\$l\"; done",
                ).address
            state(session, sender, "idle")
            state(session, receiver, "idle")
            TerminalSendRpc.send(session, receiver, "review it", caller = value(sender))
            eventually {
                TerminalReadRpc.read(session, receiver).text.contains("got:<hc from=\"$sender boss\">review it</hc>")
            }
            TerminalSendRpc.send(session, receiver, "from a person")
            eventually { TerminalReadRpc.read(session, receiver).text.contains("got:from a person") }
            assertContains(TerminalReadRpc.read(session, receiver).text, "got:from a person")
            val plainShell = run(session, "stty -echo; echo ready; while read -r l; do echo got:\"\$l\"; done").address
            awaitText(session, plainShell, "ready")
            TerminalSendRpc.send(session, plainShell, "ls", caller = value(sender))
            awaitText(session, plainShell, "got:ls")
            val shellText = TerminalReadRpc.read(session, plainShell).text
            assertFalse(shellText.contains("<hc"), shellText)
        }

    @Test
    fun viewerDraftAndDialogHoldChildNoteUntilParentIsFree() =
        scenario(framed = true, extraEnvironment = mapOf("HC_DRAFT_MS" to "10000")) { session, core ->
            val program =
                reportHelper + gateHelper(core) +
                    "r state=idle; (w busy; r state=blocked; w free; r state=idle) & " +
                    "while read -r l; do echo parent-got:\"\$l\"; done"
            val parent = run(session, program).address
            state(session, parent, "idle")
            val attach = TerminalAttachRpc.attach(session, terminal = parent, cols = 80u, rows = 24u)
            val viewer = assertNotNull(session.stream(attach.channel))
            viewer.write("my draft".encodeToByteArray())
            awaitText(session, parent, "my draft")
            val kid = child(session, parent, "r state=working; w news; r state=blocked; exec sleep 100", core)
            state(session, kid, "working")
            core.touch("news")
            state(session, kid, "blocked")
            assertFalse(TerminalReadRpc.read(session, parent).text.contains("<hc>"))
            core.touch("busy")
            state(session, parent, "blocked")
            viewer.write("\r".encodeToByteArray())
            awaitText(session, parent, "parent-got:my draft")
            assertFalse(TerminalReadRpc.read(session, parent).text.contains("<hc>"))
            core.touch("free")
            state(session, parent, "idle")
            awaitText(session, parent, "parent-got:<hc>$kid is blocked")
            TerminalSendRpc.send(session, parent, "after-note")
            awaitText(session, parent, "parent-got:after-note")
            val output = TerminalReadRpc.read(session, parent).text
            assertEquals(1, Regex("parent-got:<hc>$kid is blocked").findAll(output).count())
        }

    @Test
    fun invalidDeliveryConfigKeepsRpcResponsiveAndHoldsDraft() {
        for (setting in listOf("draft_wait", "notes_quiet")) {
            scenario(framed = true, extraEnvironment = mapOf("HC_DRAFT_MS" to "2500")) { session, core ->
                val parent =
                    run(
                        session,
                        reportHelper + "r state=idle; while read -r l; do echo parent-got:\"\$l\"; done",
                    ).address
                state(session, parent, "idle")
                val attached = TerminalAttachRpc.attach(session, terminal = parent, cols = 80u, rows = 24u)
                val viewer = assertNotNull(session.stream(attached.channel))
                val kid = child(session, parent, "r state=working; w news; exit 0", core)
                state(session, kid, "working")
                val path = core.scratch.resolve("config/herdr-core/config.toml")
                java.nio.file.Files
                    .createDirectories(path.parent)
                java.nio.file.Files
                    .writeString(path, "$setting = inf\n")
                viewer.write("my draft".encodeToByteArray())
                awaitText(session, parent, "my draft")
                core.touch("news")
                eventually { TerminalGetRpc.get(session, kid).state == "finished" }
                val parentState = withTimeout(1_000) { TerminalGetRpc.get(session, parent) }
                assertEquals(Optional.Value(true), parentState.reported)
                assertFalse(TerminalReadRpc.read(session, parent).text.contains("parent-got:"))
                val start = TimeSource.Monotonic.markNow()
                withTimeout(8_000) {
                    while (true) {
                        val current = withTimeout(1_000) { TerminalGetRpc.get(session, parent) }
                        assertEquals(Optional.Value(true), current.reported)
                        if (TerminalReadRpc.read(session, parent).text.contains("<hc>$kid exited")) break
                        delay(20)
                    }
                }
                assertTrue(start.elapsedNow().inWholeMilliseconds >= 2400, "$setting skipped the default draft hold")
            }
        }
    }

    @Test
    fun childNotesDistinguishDoneBlockedErrorAndExit() =
        scenario { session, core ->
            val parent =
                run(
                    session,
                    reportHelper + "stty -echo; r state=idle; " +
                        "while read -r l; do echo parent-got:\"\$l\"; done",
                ).address
            state(session, parent, "idle")
            val script =
                "r state=working; w done; r state=done; w blocked; r state=blocked:kind=permission; " +
                    "w error; r state=working; r state=error:msg=Ym9vbQ==; w exit; exit 3"
            val kid = child(session, parent, script, core, name = "reviewer")
            state(session, kid, "working")
            core.touch("done")
            state(session, kid, "done")
            TerminalSendRpc.send(session, parent, "done-barrier")
            awaitText(session, parent, "parent-got:done-barrier")
            assertFalse(TerminalReadRpc.read(session, parent).text.contains("<hc>"))
            core.touch("blocked")
            awaitText(session, parent, "parent-got:<hc>$kid reviewer is blocked (permission). See: hc read $kid</hc>")
            core.touch("error")
            awaitText(session, parent, "parent-got:<hc>$kid reviewer hit an error: boom. See: hc read $kid</hc>")
            core.touch("exit")
            awaitText(session, parent, "parent-got:<hc>$kid reviewer exited (exit 3). Read: hc read $kid</hc>")
            val text = TerminalReadRpc.read(session, parent).text
            assertEquals(1, Regex("is blocked").findAll(text).count())
        }

    @Test
    fun plainChildExitNotesIncludeLastNonblankLinesAndSilentFailure() =
        scenario { session, core ->
            val parent =
                run(
                    session,
                    reportHelper + "stty -echo; r state=idle; " +
                        "while read -r l; do echo parent-got:\"\$l\"; done",
                ).address
            state(session, parent, "idle")
            val success =
                child(
                    session,
                    parent,
                    "w success; for i in \$(seq 25); do echo line\$i; echo; done",
                    core,
                    name = "build",
                )
            val failure = child(session, parent, "w failure; exit 4", core)
            core.touch("success")
            awaitText(session, parent, "parent-got:<hc>$success build exited (exit 0). Last lines:")
            awaitText(session, parent, "parent-got:Read: hc read $success</hc>")
            val lines =
                TerminalReadRpc
                    .read(session, parent)
                    .text
                    .lines()
                    .map { it.trimEnd() }
            val reportedLines = lines.filter { it.matches(Regex("parent-got:line[0-9]+")) }
            assertEquals((6..25).map { "parent-got:line$it" }, reportedLines)
            assertFalse("parent-got:" in lines)
            core.touch("failure")
            awaitText(session, parent, "parent-got:<hc>$failure exited (exit 4). Read: hc read $failure</hc>")
            val waited =
                TerminalRunRpc.run(
                    session,
                    argv = shell("echo waited-for"),
                    caller = value(parent),
                    wait = Optional.Value(true),
                )
            assertContains(waited.output.valueOrEmpty(), "waited-for")
            val control = child(session, parent, "w control; exit 6", core)
            core.touch("control")
            awaitText(session, parent, "<hc>$control exited (exit 6)")
            assertFalse(TerminalReadRpc.read(session, parent).text.contains("parent-got:waited-for"))
        }

    @Test
    fun childNotesWaitUntilBlockedParentWorks() =
        scenario { session, core ->
            val script =
                "r state=blocked; w free; r state=working; stty -echo; " +
                    "while read -r l; do echo parent-got:\"\$l\"; done"
            val parent =
                run(session, reportHelper + gateHelper(core) + script).address
            state(session, parent, "blocked")
            val exited = child(session, parent, "r state=working; w exit; exit 0", core)
            val blocked =
                child(
                    session,
                    parent,
                    "r state=working; w block; r state=blocked:kind=permission; exec sleep 100",
                    core,
                )
            state(session, exited, "working")
            state(session, blocked, "working")
            core.touch("exit")
            core.touch("block")
            eventually { TerminalGetRpc.get(session, exited).state == "finished" }
            state(session, blocked, "blocked")
            assertFalse(TerminalReadRpc.read(session, parent).text.contains("<hc>"))
            core.touch("free")
            state(session, parent, "working")
            awaitText(session, parent, "<hc>$exited exited (exit 0)")
            awaitText(session, parent, "<hc>$blocked is blocked (permission)")
        }

    @Test
    fun seenAndSuppressedChildNewsDoNotReachParent() =
        scenario { session, core ->
            val parentScript =
                gateHelper(core) + "stty -echo; r state=blocked; w free; r state=idle; " +
                    "while read -r l; do echo parent-got:\"\$l\"; done"
            val parent = run(session, reportHelper + parentScript).address
            state(session, parent, "blocked")
            val readChild = child(session, parent, "r state=working; w read; r state=blocked; exec sleep 100", core)
            val waitChild = child(session, parent, "r state=working; w wait; r state=blocked; exec sleep 100", core)
            val quiet =
                child(
                    session,
                    parent,
                    "r state=working; w quiet; r state=blocked; exec sleep 100",
                    core,
                    noNotify = true,
                )
            val control = child(session, parent, "r state=working; w control; r state=blocked; exec sleep 100", core)
            listOf(readChild, waitChild, quiet, control).forEach { state(session, it, "working") }
            core.touch("read")
            state(session, readChild, "blocked")
            TerminalReadRpc.read(session, readChild, caller = value(parent))
            core.touch("wait")
            state(session, waitChild, "blocked")
            val seen =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    terminal = value(waitChild),
                    timeout = value(5.0),
                )
            assertEquals(value("blocked"), seen.status)
            core.touch("quiet")
            state(session, quiet, "blocked")
            core.touch("control")
            state(session, control, "blocked")
            core.touch("free")
            awaitText(session, parent, "<hc>$control is blocked")
            val text = TerminalReadRpc.read(session, parent).text
            listOf(readChild, waitChild, quiet).forEach { assertFalse(text.contains("<hc>$it "), text) }
        }

    @Test
    fun reportedTurnIsNotNewsAgainButSilentTurnIs() =
        scenario { session, core ->
            val parent = run(session, reportHelper + "r state=working; exec sleep 100").address
            val talker = child(session, parent, "r state=working; w talk; r state=done; exec sleep 100", core)
            val silent = child(session, parent, "r state=working; w silent; r state=done; exec sleep 100", core)
            state(session, parent, "working")
            state(session, talker, "working")
            state(session, silent, "working")
            TerminalSendRpc.send(session, parent, "my report", caller = value(talker))
            val message =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.Any),
                    timeout = value(5.0),
                )
            assertEquals("message", message.reason)
            assertEquals(value(talker), message.from)
            core.touch("talk")
            state(session, talker, "done")
            val none =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.Any),
                    timeout = value(0.3),
                )
            assertEquals("timeout", none.reason)
            core.touch("silent")
            state(session, silent, "done")
            val news =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.Any),
                    timeout = value(5.0),
                )
            assertEquals(listOf(silent), news.children.filter { it.ended }.map { it.terminal })
        }

    @Test
    @Suppress("LongMethod")
    fun queuedMessagesWakeAnyAllAndSingleChildWaitsOnce() =
        scenario { session, core ->
            val parent =
                run(
                    session,
                    reportHelper + gateHelper(core) + "r state=working; w idle; r state=idle; exec sleep 100",
                ).address
            val kid = child(session, parent, "r state=working; exec sleep 100", core)
            state(session, parent, "working")
            state(session, kid, "working")
            TerminalSendRpc.send(session, parent, "one", caller = value(kid))
            val any =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.Any),
                    timeout = value(5.0),
                )
            assertEquals("message", any.reason)
            assertEquals(value(kid), any.from)
            assertTrue(any.children.isEmpty())
            val none =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.Any),
                    timeout = value(0.3),
                )
            assertEquals("timeout", none.reason)
            TerminalSendRpc.send(session, parent, "two", caller = value(kid))
            val single =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    terminal = value(kid),
                    timeout = value(5.0),
                )
            assertEquals("message", single.reason)
            assertEquals(value(kid), single.from)
            assertFalse(single.ended)
            assertEquals(value("working"), single.status)
            TerminalSendRpc.send(session, parent, "three", caller = value(kid))
            val all =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.All),
                    timeout = value(5.0),
                )
            assertEquals("message", all.reason)
            assertEquals(value(kid), all.from)
            assertEquals("running", all.children.single().reason)
            core.touch("idle")
            state(session, parent, "idle")
            TerminalSendRpc.send(session, parent, "four", caller = value(kid))
            val idle =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.Any),
                    timeout = value(0.3),
                )
            assertEquals("timeout", idle.reason)
        }

    @Test
    fun notesDisabledAlsoDisablesSenderTagsAndChildNotes() =
        scenario(config = "notes = false\n") { session, core ->
            val echo = reportHelper + "stty -echo; r state=idle; while read -r l; do echo got:\"\$l\"; done"
            val sender = run(session, echo).address
            val receiver = run(session, echo).address
            state(session, sender, "idle")
            state(session, receiver, "idle")
            TerminalSendRpc.send(session, receiver, "review it", caller = value(sender))
            awaitText(session, receiver, "got:review it")
            assertFalse(TerminalReadRpc.read(session, receiver).text.contains("<hc"))
            val kid = child(session, sender, "r state=working; w block; r state=blocked; exec sleep 100", core)
            state(session, kid, "working")
            core.touch("block")
            state(session, kid, "blocked")
            TerminalSendRpc.send(session, sender, "barrier")
            awaitText(session, sender, "got:barrier")
            assertFalse(TerminalReadRpc.read(session, sender).text.contains("<hc>"))
        }

    @Test
    fun plainProgramDoesNotReceiveChildNote() =
        scenario { session, core ->
            val parent = run(session, "stty -echo; while read -r l; do echo got:\"\$l\"; done").address
            val kid = child(session, parent, "r state=working; w block; r state=blocked; exec sleep 100", core)
            state(session, kid, "working")
            core.touch("block")
            state(session, kid, "blocked")
            TerminalSendRpc.send(session, parent, "barrier")
            awaitText(session, parent, "got:barrier")
            assertFalse(TerminalReadRpc.read(session, parent).text.contains("<hc>"))
        }

    @Test
    fun allChildrenWaitCountsUnreportedStartingChild() =
        scenario { session, core ->
            val parent = run(session, "exec sleep 100").address
            val idle = child(session, parent, "r state=idle; exec sleep 100", core)
            val busy = child(session, parent, "r state=working; w busy; r state=done; exec sleep 100", core)
            val starting = child(session, parent, "w start; r state=working; r state=done; exec sleep 100", core)
            state(session, idle, "idle")
            state(session, busy, "working")
            core.touch("busy")
            state(session, busy, "done")
            val pending =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.All),
                    timeout = value(0.3),
                )
            assertFalse(pending.ended)
            assertEquals("running", pending.children.single { it.terminal == starting }.reason)
            core.touch("start")
            state(session, starting, "done")
            val all =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.All),
                    timeout = value(5.0),
                )
            assertTrue(all.ended)
            assertEquals(
                setOf(idle, busy, starting),
                all.children
                    .filter { it.ended }
                    .map { it.terminal }
                    .toSet(),
            )
        }

    @Test
    fun allChildrenWaitIncludesExitAndWaitsForNewWork() =
        scenario { session, core ->
            val parent = run(session, "exec sleep 100").address
            val gone = child(session, parent, "exit 7", core)
            val late =
                child(
                    session,
                    parent,
                    "r state=idle; w start; r state=working; w end; r state=done; exec sleep 100",
                    core,
                )
            val busy = child(session, parent, "r state=working; w finish; r state=done; exec sleep 100", core)
            state(session, late, "idle")
            state(session, busy, "working")
            eventually { TerminalGetRpc.get(session, gone).state == "finished" }
            core.touch("start")
            state(session, late, "working")
            core.touch("finish")
            state(session, busy, "done")
            val pending =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.All),
                    timeout = value(0.3),
                )
            assertFalse(pending.ended)
            core.touch("end")
            state(session, late, "done")
            val all =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.All),
                    timeout = value(5.0),
                )
            assertTrue(all.ended)
            assertEquals(value(7), all.children.single { it.terminal == gone }.exitCode)
        }

    @Test
    fun anyChildWaitConsumesEachChildNewsOnce() =
        scenario { session, core ->
            val parent = run(session, "exec sleep 100").address
            val first =
                child(
                    session,
                    parent,
                    "r state=idle; w first; r state=working; r state=done; exec sleep 100",
                    core,
                )
            val second =
                child(
                    session,
                    parent,
                    "r state=idle; w second; r state=working; r state=done; exec sleep 100",
                    core,
                )
            state(session, first, "idle")
            state(session, second, "idle")
            val idle =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.Any),
                    timeout = value(0.3),
                )
            assertEquals("timeout", idle.reason)
            core.touch("first")
            state(session, first, "done")
            val one =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.Any),
                    timeout = value(5.0),
                )
            assertEquals(listOf(first), one.children.filter { it.ended }.map { it.terminal })
            val consumed =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.Any),
                    timeout = value(0.3),
                )
            assertEquals("timeout", consumed.reason)
            core.touch("second")
            state(session, second, "done")
            val two =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.Any),
                    timeout = value(5.0),
                )
            assertEquals(listOf(second), two.children.filter { it.ended }.map { it.terminal })
        }

    @Test
    fun childWaitRejectsOutputFilterWithoutDisablingValidWait() =
        scenario { session, core ->
            val parent = run(session, "exec sleep 100").address
            val kid = child(session, parent, "r state=working; w finish; r state=done; exec sleep 100", core)
            state(session, kid, "working")
            val error =
                assertFailsWith<RpcException> {
                    TerminalWaitRpc.wait(
                        session,
                        caller = value(parent),
                        children = value(Children.Any),
                        output = value("needle"),
                        timeout = value(1.0),
                    )
                }
            assertEquals(
                "invalid_params",
                error.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
            core.touch("finish")
            state(session, kid, "done")
            val valid =
                TerminalWaitRpc.wait(
                    session,
                    caller = value(parent),
                    children = value(Children.Any),
                    timeout = value(5.0),
                )
            assertEquals(listOf(kid), valid.children.filter { it.ended }.map { it.terminal })
        }

    @Test
    fun callerIdentityDoesNotCrossIsolatedSessions() {
        PinnedCoreFixture.start().use { here ->
            PinnedCoreFixture.start().use { there ->
                runBlocking {
                    withTimeout(30_000) {
                        val local = HerdrSession.connect(LocalProcessTransport.start(here.transportConfig()))
                        val remote = HerdrSession.connect(LocalProcessTransport.start(there.transportConfig()))
                        try {
                            val stranger = run(remote, "exec sleep 100").address
                            assertEquals("t1", stranger)
                            val config = there.transportConfig()
                            val names =
                                listOf("HC_SESSION", "HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME")
                            val environment =
                                names.joinToString(" ") { "$it=${quote(config.environment.getValue(it))}" }
                            val binary = quote(config.executable)
                            val script =
                                "$binary run --bg --name same sleep 100 || exit 11; " +
                                    "env $environment $binary run --bg --name across sleep 100 || exit 12; " +
                                    "echo children-started; exec sleep 100"
                            val parent = run(local, script).address
                            assertEquals("t1", parent)
                            awaitText(local, parent, "children-started")
                            assertEquals(value(parent), TerminalGetRpc.get(local, "same").parent)
                            assertEquals(OptionalNullable.Null, TerminalGetRpc.get(remote, "across").parent)
                        } finally {
                            remote.close()
                            local.close()
                        }
                    }
                }
            }
        }
    }

    private fun quote(text: String) = "'" + text.replace("'", "'" + '"' + "'" + '"' + "'") + "'"

    private suspend fun awaitText(
        session: HerdrSession,
        terminal: String,
        expected: String,
    ) {
        eventually { TerminalReadRpc.read(session, terminal).text.contains(expected) }
    }

    private fun scenario(
        config: String? = null,
        framed: Boolean = false,
        extraEnvironment: Map<String, String> = emptyMap(),
        block: suspend (HerdrSession, PinnedCoreFixture) -> Unit,
    ) {
        val environment = mapOf("HC_QUIET_MS" to "0", "HC_STARTED_MS" to "1000") + extraEnvironment
        PinnedCoreFixture.start(environment).use { core ->
            if (config != null) {
                val path = core.scratch.resolve("config/herdr-core/config.toml")
                java.nio.file.Files
                    .createDirectories(path.parent)
                java.nio.file.Files
                    .writeString(path, config)
            }
            runBlocking {
                withTimeout(30_000) {
                    val session =
                        HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = framed)
                    try {
                        block(session, core)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    private suspend fun run(
        session: HerdrSession,
        script: String,
    ) = TerminalRunRpc.run(session, argv = shell(script))

    private suspend fun child(
        session: HerdrSession,
        parent: String,
        script: String,
        core: PinnedCoreFixture,
        name: String? = null,
        noNotify: Boolean = false,
    ): String {
        val helpers = reportHelper + gateHelper(core)
        return TerminalRunRpc
            .run(
                session,
                argv = shell(helpers + script),
                parent = value(parent),
                name = if (name == null) OptionalNullable.Omitted else value(name),
                noNotify = Optional.Value(noNotify),
            ).address
    }

    private suspend fun state(
        session: HerdrSession,
        terminal: String,
        expected: String,
    ) = eventually {
        (TerminalGetRpc.get(session, terminal).status as? OptionalNullable.Value)?.value?.state == expected
    }

    private suspend fun eventually(predicate: suspend () -> Boolean) {
        withTimeout(8_000) { while (!predicate()) delay(20) }
    }

    private fun gateHelper(core: PinnedCoreFixture) =
        "w(){ while [ ! -e '${core.scratch}/'\"\$1\" ]; " +
            "do sleep 0.02; done; }; "

    private fun OptionalNullable<String>.valueOrEmpty() = (this as? OptionalNullable.Value)?.value.orEmpty()

    private val reportHelper = """r(){ printf '\033]7501;%s\033\\' "${'$'}1"; }; """

    private fun shell(script: String) = Optional.Value(listOf("sh", "-c", script))

    private fun <T> value(value: T) = OptionalNullable.Value(value)
}
