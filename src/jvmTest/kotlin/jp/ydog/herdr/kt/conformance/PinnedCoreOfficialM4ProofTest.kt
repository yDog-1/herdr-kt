package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.IdleOrWorking
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerRestartRpc
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalInterruptRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeysRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.RpcOutcomeUnknownException
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Suppress("LargeClass")
class PinnedCoreOfficialM4ProofTest {
    /**
     * HerdrSession.kt:325-345 removes the local request and preserves coroutine cancellation.
     * A written send can still reach Core: the terminal observes '^' as byte 5e. An SDK request
     * deadline, unlike caller cancellation, reports RpcOutcomeUnknownException after the write.
     */
    @Test
    fun writtenSendMayArriveAfterCancellation() =
        draftScenario { core, viewer, _, timeoutSender, terminal, stream ->
            val observed = SendWriteObserver(LocalProcessTransport.start(core.transportConfig()))
            val sender = HerdrSession.connect(observed)
            try {
                stream.write("draft".encodeToByteArray())
                awaitText(viewer, terminal, "64 72 61 66 74")
                coroutineScope {
                    val pending = async { TerminalSendRpc.send(sender, terminal, "^") }
                    withTimeout(2_000) { observed.written.await() }
                    assertNull(withTimeoutOrNull(300) { pending.await() })
                    withTimeout(1_000) {
                        TerminalInterruptRpc.interrupt(viewer, terminal, timeout = OptionalNullable.Value(0.0))
                    }
                    pending.cancelAndJoin()
                    assertFailsWith<CancellationException> { pending.await() }
                    val params =
                        buildJsonObject {
                            put("terminal", terminal)
                            put("text", "~")
                        }
                    assertFailsWith<RpcOutcomeUnknownException> {
                        timeoutSender.call("terminal.send", params, timeoutMillis = 500)
                    }
                    withTimeout(1_000) {
                        TerminalInterruptRpc.interrupt(viewer, terminal, timeout = OptionalNullable.Value(0.0))
                    }
                    stream.write(byteArrayOf(13))
                    awaitText(viewer, terminal, "5e")
                    awaitText(viewer, terminal, "7e")
                    TerminalSendRpc.send(viewer, terminal, "z")
                    awaitText(viewer, terminal, "7a")
                }
            } finally {
                sender.close()
            }
        }

    private class SendWriteObserver(
        private val delegate: ByteStreamTransport,
    ) : ByteStreamTransport by delegate {
        val written = CompletableDeferred<Unit>()
        private val output = StringBuilder()

        override suspend fun write(
            source: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            val count = delegate.write(source, offset, length)
            output.append(source.decodeToString(offset, offset + count))
            if (output.contains(""""method":"terminal.send"""") && output.contains('\n')) written.complete(Unit)
            return count
        }
    }

    @Test
    fun nonReadingTerminalAcceptsLargeSendWithoutBackpressureSignal() =
        withCore { session ->
            val terminal = start(session, "stty raw -echo; echo deaf; sleep 100")
            awaitText(session, terminal, "deaf")
            val accepted = withTimeout(2_000) { TerminalSendRpc.send(session, terminal, "x".repeat(256 * 1024)) }
            assertEquals(0uL, accepted.turn)
            assertEquals(OptionalNullable.Null, accepted.started)
            assertEquals(OptionalNullable.Null, accepted.status)
            assertEquals(OptionalNullable.Omitted, accepted.wait)
            val other = withTimeout(5_000) { start(session, "echo still-fine; sleep 100") }
            awaitText(session, other, "still-fine")
        }

    @Test
    fun viewerDraftHoldsSendUntilEnter() =
        draftScenario { _, viewer, sender, _, terminal, stream ->
            stream.write("draft".encodeToByteArray())
            awaitText(viewer, terminal, "64 72 61 66 74")
            coroutineScope {
                val pending = async { TerminalSendRpc.send(sender, terminal, "X") }
                assertNull(withTimeoutOrNull(300) { pending.await() })
                stream.write(byteArrayOf(13))
                withTimeout(2_000) { pending.await() }
                awaitText(viewer, terminal, "58")
            }
        }

    @Test
    fun heldSendsStayOrderedAndInterruptDoesNotWaitForNextDraft() =
        draftScenario { _, viewer, sender, secondSender, terminal, stream ->
            stream.write("draft".encodeToByteArray())
            awaitText(viewer, terminal, "64 72 61 66 74")
            coroutineScope {
                val first = async { TerminalSendRpc.send(sender, terminal, "X") }
                assertNull(withTimeoutOrNull(300) { first.await() })
                val second = async { TerminalSendRpc.send(secondSender, terminal, "Y") }
                assertNull(withTimeoutOrNull(300) { second.await() })
                stream.write(byteArrayOf(13))
                awaitText(viewer, terminal, "58")
                stream.write("next".encodeToByteArray())
                awaitText(viewer, terminal, "6e 65 78 74")
                assertNull(withTimeoutOrNull(300) { second.await() }, "next draft must hold the second send")
                withTimeout(1_000) {
                    TerminalInterruptRpc.interrupt(viewer, terminal, timeout = OptionalNullable.Value(0.0))
                }
                stream.write(byteArrayOf(13))
                withTimeout(3_000) {
                    first.await()
                    second.await()
                }
                val output = awaitText(viewer, terminal, "59")
                assertTrue(output.indexOf("58") < output.indexOf("59"), output)
            }
        }

    @Test
    fun restartPreservesDraftAndItsOriginalDeadline() {
        val env =
            mapOf(
                "HC_SETTLE_MS" to "0",
                "HC_QUIET_MS" to "0",
                "HC_DRAFT_MS" to "4000",
                "HC_STARTED_MS" to "100",
                "HC_FOREGROUND_MS" to "60000",
            )
        PinnedCoreFixture.start(env).use { core ->
            runBlocking {
                withTimeout(25_000) {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val viewer = HerdrSession.connect(transport, framed = true)
                    val terminal =
                        start(
                            viewer,
                            "stty raw -echo; echo ready; " +
                                "while c=\u0024(dd bs=1 count=1 2>/dev/null | od -An -tx1) " +
                                "&& [ -n \"\u0024c\" ]; do printf ' %s' \u0024c; done",
                        )
                    val attached = TerminalAttachRpc.attach(viewer, 80u, 24u, terminal)
                    val stream = assertNotNull(viewer.stream(attached.channel))
                    awaitText(viewer, terminal, "ready")
                    val began = System.nanoTime()
                    stream.write("draft".encodeToByteArray())
                    awaitText(viewer, terminal, "64 72 61 66 74")
                    delay(1_800)
                    assertTrue(ServerRestartRpc.restart(viewer).stopped)
                    withTimeout(10_000) { transport.awaitExit() }
                    viewer.close()
                    val resumedTransport = LocalProcessTransport.start(core.transportConfig())
                    val resumed = HerdrSession.connect(resumedTransport, framed = true)
                    try {
                        coroutineScope {
                            val pending = async { TerminalSendRpc.send(resumed, terminal, "X") }
                            assertNull(withTimeoutOrNull(1_200) { pending.await() }, "restored draft must hold send")
                            withTimeout(4_000) { pending.await() }
                        }
                        val elapsed = (System.nanoTime() - began) / 1_000_000
                        assertTrue(elapsed >= 3_900, "draft deadline elapsed in $elapsed ms")
                        assertTrue(elapsed < 5_500, "draft clock restarted: $elapsed ms")
                        awaitText(resumed, terminal, "58")
                        val nextAttach = TerminalAttachRpc.attach(resumed, 80u, 24u, terminal)
                        val nextStream = assertNotNull(resumed.stream(nextAttach.channel))
                        nextStream.write("next".encodeToByteArray())
                        awaitText(resumed, terminal, "6e 65 78 74")
                        assertTrue(ServerRestartRpc.restart(resumed).stopped)
                        withTimeout(10_000) { resumedTransport.awaitExit() }
                    } finally {
                        resumed.close()
                    }
                    submitRestoredDraft(core, terminal)
                }
            }
        }
    }

    private suspend fun submitRestoredDraft(
        core: PinnedCoreFixture,
        terminal: String,
    ) {
        val restored = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
        try {
            val attached = TerminalAttachRpc.attach(restored, 80u, 24u, terminal)
            val stream = assertNotNull(restored.stream(attached.channel))
            stream.write("\r\u001b[A".encodeToByteArray())
            awaitText(restored, terminal, "0d 1b 5b 41")
            withTimeout(1_200) { TerminalSendRpc.send(restored, terminal, "Y") }
            awaitText(restored, terminal, "59")
        } finally {
            restored.close()
        }
    }

    @Test
    fun invalidDeliveryConfigKeepsTerminalUsable() =
        draftScenario { core, viewer, sender, _, terminal, _ ->
            val config = core.scratch.resolve("config/herdr-core/config.toml")
            Files.createDirectories(config.parent)
            for (setting in listOf("draft_wait", "notes_quiet")) {
                for (value in listOf("inf", "-inf", "nan", "1e100")) {
                    Files.writeString(config, "$setting = $value\n")
                    TerminalSendRpc.send(sender, terminal, "x")
                }
            }
            Files.writeString(config, "draft_wait = 0\nnotes_quiet = 0\n")
            TerminalSendRpc.send(sender, terminal, "z")
            awaitText(viewer, terminal, "7a")
        }

    @Test
    fun draftConfigZeroKeepsQuietButDisablesDraftHold() =
        draftScenario(quiet = "800") { core, viewer, sender, _, terminal, stream ->
            val config = core.scratch.resolve("config/herdr-core/config.toml")
            Files.createDirectories(config.parent)
            Files.writeString(config, "draft_wait = 2.0\n")
            stream.write("draft".encodeToByteArray())
            awaitText(viewer, terminal, "64 72 61 66 74")
            coroutineScope {
                val held = async { TerminalSendRpc.send(sender, terminal, "X") }
                assertNull(withTimeoutOrNull(1_200) { held.await() }, "configured draft wait must hold send")
                stream.write(byteArrayOf(13))
                withTimeout(2_000) { held.await() }
                awaitText(viewer, terminal, "58")
                Files.writeString(config, "draft_wait = 0\n")
                stream.write("next".encodeToByteArray())
                awaitText(viewer, terminal, "6e 65 78 74")
                val quiet = async { TerminalSendRpc.send(sender, terminal, "Y") }
                assertNull(withTimeoutOrNull(400) { quiet.await() }, "zero retains quiet wait")
                withTimeout(2_000) { quiet.await() }
                awaitText(viewer, terminal, "59")
            }
        }

    @Test
    fun arrowInputImposesQuietBeforeSend() =
        draftScenario(quiet = "1000") { _, viewer, sender, _, terminal, stream ->
            stream.write("\u001b[A".encodeToByteArray())
            awaitText(viewer, terminal, "1b 5b 41")
            coroutineScope {
                val pending = async { TerminalSendRpc.send(sender, terminal, "X") }
                assertNull(withTimeoutOrNull(400) { pending.await() }, "arrow input must impose quiet")
                withTimeout(3_000) { pending.await() }
                awaitText(viewer, terminal, "58")
            }
        }

    private fun draftScenario(
        quiet: String = "0",
        test: suspend (PinnedCoreFixture, HerdrSession, HerdrSession, HerdrSession, String, ChannelStream) -> Unit,
    ) {
        PinnedCoreFixture
            .start(
                mapOf(
                    "HC_SETTLE_MS" to "0",
                    "HC_QUIET_MS" to quiet,
                    "HC_DRAFT_MS" to "5000",
                    "HC_STARTED_MS" to "100",
                    "HC_FOREGROUND_MS" to "60000",
                ),
            ).use { core ->
                runBlocking {
                    withTimeout(30_000) {
                        val viewer =
                            HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                        val sender = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                        val second = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                        try {
                            val terminal =
                                start(
                                    viewer,
                                    "stty raw -echo; r state=idle; echo ready; " +
                                        "while c=\u0024(dd bs=1 count=1 2>/dev/null | od -An -tx1) " +
                                        "&& [ -n \"\u0024c\" ]; do printf ' %s' \u0024c; done",
                                )
                            val attached = TerminalAttachRpc.attach(viewer, 80u, 24u, terminal)
                            val stream = assertNotNull(viewer.stream(attached.channel))
                            awaitText(viewer, terminal, "ready")
                            test(core, viewer, sender, second, terminal, stream)
                        } finally {
                            second.close()
                            sender.close()
                            viewer.close()
                        }
                    }
                }
            }
    }

    @Test
    fun reportedStartupSettlesBeforeDelivery() = startupDelivery(firstOutput = true)

    @Test
    fun immediateSendWaitsForFirstOutputAndSettling() = startupDelivery(firstOutput = false)

    private fun startupDelivery(firstOutput: Boolean) =
        withStartupCore { core, session ->
            val gate = core.scratch.resolve("release")
            val initial =
                if (firstOutput) "r state=idle; echo BOOT;" else "while [ ! -e $gate.first ]; do sleep 0.02; done;"
            val script =
                "$initial stty -echo; " +
                    "while [ ! -e $gate ]; do echo BOOT; " +
                    """read -r -t 0.02 l; if [ -n "${'$'}l" ]; then echo "${'$'}l" >> $gate.early; fi; done; """ +
                    "r state=idle; while read -r l; do echo GOT:\u0024l; r state=working; r state=done; done"
            val terminal = startBash(session, script)
            if (firstOutput) {
                awaitState(session, terminal, "idle")
                awaitText(session, terminal, "BOOT")
            }
            val observer = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
            try {
                coroutineScope {
                    val sent = async { TerminalSendRpc.send(session, terminal, "hello") }
                    assertNull(withTimeoutOrNull(250) { sent.await() }, "send must wait during startup")
                    if (!firstOutput) {
                        core.touch("release.first")
                        awaitText(observer, terminal, "BOOT")
                        assertNull(withTimeoutOrNull(250) { sent.await() }, "send must wait while output continues")
                    }
                    core.touch("release")
                    assertEquals(OptionalNullable.Value(true), withTimeout(7_000) { sent.await() }.started)
                    val output = awaitText(session, terminal, "GOT:hello")
                    assertFalse(
                        java.nio.file.Files
                            .exists(core.scratch.resolve("release.early")),
                        output,
                    )
                }
            } finally {
                observer.close()
            }
        }

    @Test
    fun unsettledStartupRefusesWithoutTypingAndRecovers() =
        withStartupCore { core, session ->
            val gate = core.scratch.resolve("release")
            val terminal =
                startBash(
                    session,
                    "stty -echo; " +
                        "while [ ! -e $gate ]; do echo BOOT; " +
                        """read -r -t 0.02 l; if [ -n "${'$'}l" ]; then echo "${'$'}l" >> $gate.early; fi; done; """ +
                        "r state=idle; while read -r l; do echo GOT:\u0024l; done",
                )
            awaitText(session, terminal, "BOOT")
            val error = assertFailsWith<RpcException> { TerminalSendRpc.send(session, terminal, "refused") }
            assertEquals(
                "unavailable",
                error.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
            assertTrue(
                error.data
                    .jsonObject
                    .getValue("hint")
                    .jsonPrimitive.content
                    .contains("nothing was typed"),
            )
            core.touch("release")
            awaitState(session, terminal, "idle")
            TerminalSendRpc.send(session, terminal, "after")
            val text = awaitText(session, terminal, "GOT:after")
            assertFalse(
                java.nio.file.Files
                    .exists(core.scratch.resolve("release.early")),
                text,
            )
            assertFalse(text.contains("GOT:refused"), text)
        }

    private fun withStartupCore(test: suspend (PinnedCoreFixture, HerdrSession) -> Unit) {
        PinnedCoreFixture
            .start(
                mapOf(
                    "HC_SETTLE_MS" to "800",
                    "HC_QUIET_MS" to "0",
                    "HC_STARTED_MS" to "1500",
                    "HC_FOREGROUND_MS" to "60000",
                ),
            ).use { core ->
                runBlocking {
                    withTimeout(30_000) {
                        val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                        try {
                            test(core, session)
                        } finally {
                            session.close()
                        }
                    }
                }
            }
    }

    private suspend fun startBash(
        session: HerdrSession,
        body: String,
    ): String =
        TerminalRunRpc
            .run(
                session,
                argv = Optional.Value(listOf("bash", "-c", """r(){ printf '\033]7501;%s\033\\' "${'$'}1"; }; $body""")),
            ).address

    @Test
    fun interruptReportsObservedOutcomes() =
        withCore(foregroundMillis = "50") { session ->
            val stops =
                start(
                    session,
                    "stty raw -echo; r state=working; " +
                        "dd bs=1 count=1 >/dev/null 2>&1; r state=idle; sleep 100",
                )
            val stubborn = start(session, "stty raw -echo; r state=working; sleep 100")
            // python3 provides a direct raw-mode reader, avoiding shell exit clearing the working status.
            val exitOnInterrupt =
                """
                import os, tty
                tty.setraw(0)
                os.write(1, b"\x1b]7501;state=working\x1b\\")
                os.read(0, 1)
                """.trimIndent()
            val exits =
                TerminalRunRpc.run(session, argv = Optional.Value(listOf("python3", "-c", exitOnInterrupt))).address
            for (terminal in listOf(stops, stubborn, exits)) awaitState(session, terminal, "working")

            suspend fun interrupt(terminal: String) =
                TerminalInterruptRpc.interrupt(session, terminal, timeout = OptionalNullable.Value(1.0))
            val stopped = interrupt(stops)
            assertEquals("stopped", stopped.outcome)
            assertEquals("esc", stopped.key)
            assertEquals("still_working", interrupt(stubborn).outcome)
            assertEquals("exited", interrupt(exits).outcome)
            val shell = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-i"))).address
            TerminalSendRpc.send(session, shell, "env --default-signal=INT sleep 100")
            withTimeout(5_000) {
                while ((TerminalGetRpc.get(session, shell).foreground as? OptionalNullable.Value)?.value?.argv !=
                    listOf("sleep", "100")
                ) {
                    delay(25)
                }
            }
            val shellStop = interrupt(shell)
            assertEquals("stopped", shellStop.outcome)
            assertEquals("ctrl+c", shellStop.key)
            val deaf = start(session, "trap '' INT; echo deaf; while :; do sleep 0.1; done")
            awaitText(session, deaf, "deaf")
            val unknown = interrupt(deaf)
            assertEquals("unknown", unknown.outcome)
            assertEquals("ctrl+c", unknown.key)
            awaitTerminal(session, exits) { it.state == "finished" }
            val finished = assertFailsWith<RpcException> { TerminalSendRpc.send(session, exits, "x") }
            assertEquals(
                "finished",
                finished.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
        }

    @Test
    fun agentClearKeysReleaseTrackedDraft() {
        for (clear in listOf("enter", "ctrl+c", "ctrl+u")) {
            PinnedCoreFixture
                .start(
                    mapOf(
                        "HC_SETTLE_MS" to "0",
                        "HC_QUIET_MS" to "0",
                        "HC_DRAFT_MS" to "5000",
                        "HC_FOREGROUND_MS" to "60000",
                    ),
                ).use { core ->
                    runBlocking {
                        withTimeout(20_000) {
                            val viewer =
                                HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                            val sender = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                            try {
                                val terminal =
                                    start(
                                        viewer,
                                        "stty raw -echo; echo ready; " +
                                            "while c=\u0024(dd bs=1 count=1 2>/dev/null | od -An -tx1) " +
                                            "&& [ -n \"\u0024c\" ]; do printf ' %s' \u0024c; done",
                                    )
                                val attached = TerminalAttachRpc.attach(viewer, 80u, 24u, terminal)
                                val stream = assertNotNull(viewer.stream(attached.channel))
                                awaitText(viewer, terminal, "ready")
                                stream.write("draft".encodeToByteArray())
                                awaitText(viewer, terminal, "64 72 61 66 74")
                                coroutineScope {
                                    val pending = async { TerminalSendRpc.send(sender, terminal, "X") }
                                    assertNull(
                                        withTimeoutOrNull(300) { pending.await() },
                                        "draft must hold send before $clear",
                                    )
                                    TerminalKeysRpc.keys(viewer, listOf(clear), terminal)
                                    withTimeout(2_000) { pending.await() }
                                    awaitText(viewer, terminal, "58")
                                }
                            } finally {
                                sender.close()
                                viewer.close()
                            }
                        }
                    }
                }
        }
    }

    @Test
    fun sendPastesAndReportsStartedStates() =
        withCore { session ->
            val reporting =
                start(
                    session,
                    """printf '\033[?2004h'; stty -echo; r state=idle; """ +
                        """while read -r l; do r state=working; """ +
                        """printf '%s' "${'$'}l" | od -An -c | tr -d ' \n'; echo; r state=done; done""",
                )
            awaitState(session, reporting, "idle")
            val sent = TerminalSendRpc.send(session, reporting, "hello-world")
            assertEquals(OptionalNullable.Value("idle"), sent.status)
            assertEquals(0uL, sent.turn)
            assertEquals(OptionalNullable.Value(true), sent.started)
            awaitText(session, reporting, "033[200~hello-world033[201~")
            withTimeout(5_000) {
                while (TerminalGetRpc.get(session, reporting).turn != Optional.Value(1uL)) delay(25)
            }
            val lazy = start(session, "stty -echo; r state=idle; while read -r l; do echo got; done")
            awaitState(session, lazy, "idle")
            assertEquals(OptionalNullable.Value(false), TerminalSendRpc.send(session, lazy, "x").started)
            val silent = start(session, "cat")
            assertEquals(OptionalNullable.Null, TerminalSendRpc.send(session, silent, "x").started)
        }

    @Test
    fun negativeTimeoutsAreRejectedWithoutTyping() =
        withCore { session ->
            val terminal = start(session, "stty -echo; r state=idle; while read -r l; do echo got:\u0024l; done")
            awaitState(session, terminal, "idle")
            val send =
                assertFailsWith<RpcException> {
                    TerminalSendRpc.send(
                        session,
                        terminal,
                        "refused",
                        timeout = OptionalNullable.Value(-1.0),
                        wait = Optional.Value(true),
                    )
                }
            assertEquals(
                "invalid_params",
                send.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
            val interrupt =
                assertFailsWith<RpcException> {
                    TerminalInterruptRpc.interrupt(session, terminal, timeout = OptionalNullable.Value(-1.0))
                }
            assertEquals(
                "invalid_params",
                interrupt.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
            TerminalSendRpc.send(session, terminal, "after")
            assertFalse(awaitText(session, terminal, "got:after").contains("got:refused"))
        }

    @Test
    fun blockedAndConditionalSendsRefuseWithoutTyping() =
        withCore { session ->
            val terminal =
                start(
                    session,
                    "stty -echo; r state=blocked:kind=permission; " +
                        "while read -r l; do echo got:\u0024l; r state=idle; done",
                )
            awaitState(session, terminal, "blocked")
            val blocked = assertFailsWith<RpcException> { TerminalSendRpc.send(session, terminal, "refused") }
            assertEquals(
                "blocked",
                blocked.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
            TerminalSendRpc.send(session, terminal, "forced", force = Optional.Value(true))
            awaitText(session, terminal, "got:forced")
            awaitState(session, terminal, "idle")
            val mismatch =
                assertFailsWith<RpcException> {
                    TerminalSendRpc.send(
                        session,
                        terminal,
                        "mismatch",
                        `if` = OptionalNullable.Value(IdleOrWorking.Working),
                    )
                }
            assertEquals(
                "status_mismatch",
                mismatch.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
            TerminalSendRpc.send(session, terminal, "after")
            val text = awaitText(session, terminal, "got:after")
            assertFalse(text.contains("got:refused"))
            assertFalse(text.contains("got:mismatch"))
        }

    @Test
    fun keysRespectApplicationCursorModeAndRejectUnknownNames() =
        withCore { session ->
            val terminal =
                start(
                    session,
                    """stty raw -echo; printf '\033[?1hready\n'; """ +
                        """while c=${'$'}(dd bs=1 count=1 2>/dev/null | od -An -tx1) """ +
                        """&& [ -n "${'$'}c" ]; do printf ' %s' ${'$'}c; done""",
                )
            awaitText(session, terminal, "ready")
            TerminalKeysRpc.keys(session, listOf("up", "ctrl+c", "a"), terminal)
            awaitText(session, terminal, "1b 4f 41 03 61")
            val error = assertFailsWith<RpcException> { TerminalKeysRpc.keys(session, listOf("hyper+q"), terminal) }
            assertEquals(
                "invalid_params",
                error.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
        }

    private fun withCore(
        foregroundMillis: String = "60000",
        test: suspend (HerdrSession) -> Unit,
    ) {
        PinnedCoreFixture
            .start(
                mapOf(
                    "HC_SETTLE_MS" to "0",
                    "HC_QUIET_MS" to "0",
                    "HC_STARTED_MS" to "1500",
                    "HC_FOREGROUND_MS" to foregroundMillis,
                ),
            ).use { core ->
                runBlocking {
                    withTimeout(30_000) {
                        val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                        try {
                            test(session)
                        } finally {
                            session.close()
                        }
                    }
                }
            }
    }

    private suspend fun start(
        session: HerdrSession,
        body: String,
    ): String =
        TerminalRunRpc
            .run(
                session,
                argv = Optional.Value(listOf("sh", "-c", """r(){ printf '\033]7501;%s\033\\' "${'$'}1"; }; $body""")),
            ).address

    private suspend fun awaitState(
        session: HerdrSession,
        terminal: String,
        state: String,
    ) = awaitTerminal(session, terminal) { (it.status as? OptionalNullable.Value)?.value?.state == state }

    private suspend fun awaitTerminal(
        session: HerdrSession,
        terminal: String,
        ready: (Terminal) -> Boolean,
    ) {
        withTimeout(5_000) {
            while (!ready(TerminalGetRpc.get(session, terminal))) delay(25)
        }
    }

    private suspend fun awaitText(
        session: HerdrSession,
        terminal: String,
        marker: String,
    ): String =
        withTimeout(5_000) {
            while (true) {
                val text = TerminalReadRpc.read(session, terminal).text
                if (text.contains(marker)) return@withTimeout text
                delay(25)
            }
            error("unreachable")
        }
}
