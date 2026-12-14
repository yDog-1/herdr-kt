package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.DocEvent
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.LabelsEvent
import jp.ydog.herdr.kt.events.MissedNotification
import jp.ydog.herdr.kt.events.StatusEvent
import jp.ydog.herdr.kt.events.TitleEvent
import jp.ydog.herdr.kt.rpc.generated.DocGetResult
import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.HolderInfo
import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineListRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRenameRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerRestartRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStopRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.readTextUntil
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PinnedCoreOfficialDocsProofTest {
    @Test
    fun documentFiltersDeliverOrderedEventsAndSnapshots() =
        withCore { session, _ ->
            val terminal = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "100"))).address
            val named = Events.subscribe(session, docs = listOf("app"))
            val all = Events.subscribe(session)
            val selected = Events.subscribe(session, terminal = terminal)
            assertTrue(named.snapshot.terminals.isEmpty())
            assertEquals(listOf(terminal), all.snapshot.terminals.map { it.address })
            DocSetRpc.set(session, "other", JsonPrimitive(1), 0u)
            DocSetRpc.set(session, "app", JsonPrimitive(2), 0u)
            TerminalLabelRpc.label(session, terminal = terminal, labels = mapOf("test" to "yes"))
            val first = assertIs<DocEvent>(all.receive())
            val second = assertIs<DocEvent>(all.receive())
            val filtered = assertIs<DocEvent>(named.receive())
            val labels = assertIs<LabelsEvent>(selected.receive())
            assertEquals(listOf("other", "app"), listOf(first.name, second.name))
            assertEquals("app", filtered.name)
            assertEquals(second.seq, filtered.seq)
            assertEquals(1uL, filtered.version)
            assertEquals(terminal, labels.terminal)
            assertEquals("yes", labels.labels["test"])
            assertTrue(second.seq < labels.seq)
        }

    @Test
    fun exactlyOneConcurrentDocumentWriterWins() =
        withCore { first, core ->
            val second = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
            try {
                val gate = CompletableDeferred<Unit>()
                val results =
                    coroutineScope {
                        listOf(first, second)
                            .mapIndexed { value, session ->
                                async {
                                    gate.await()
                                    try {
                                        DocSetRpc.set(session, "app", JsonPrimitive(value), 0u)
                                        "success"
                                    } catch (error: RpcException) {
                                        error.data!!
                                            .jsonObject
                                            .getValue("kind")
                                            .jsonPrimitive.content
                                    }
                                }
                            }.also { gate.complete(Unit) }
                            .map { it.await() }
                    }
                assertEquals(listOf("conflict", "success"), results.sorted())
                val result = DocGetRpc.get(first, "app")
                assertEquals(1uL, result.version)
                assertTrue(result.value == JsonPrimitive(0) || result.value == JsonPrimitive(1))
            } finally {
                second.close()
            }
        }

    @Test
    fun invalidDocumentsDoNotChangeVersion() =
        withCore { session, _ ->
            for (name in listOf("", "bad/name", "t1")) {
                val error = assertFailsWith<RpcException> { DocGetRpc.get(session, name) }
                assertEquals(
                    "invalid_params",
                    error.data!!
                        .jsonObject
                        .getValue("kind")
                        .jsonPrimitive.content,
                )
            }
            val error =
                assertFailsWith<RpcException> {
                    DocSetRpc.set(session, "app", JsonPrimitive("x".repeat(1024 * 1024)), 0u)
                }
            assertEquals(
                "invalid_params",
                error.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
            assertEquals(DocGetResult(JsonNull, 0u), DocGetRpc.get(session, "app"))
            assertEquals(1uL, DocSetRpc.set(session, "app", JsonPrimitive(true), 0u).version)
        }

    @Test
    fun terminalReadPreservesGraphemeText() =
        withCore { session, _ ->
            val terminal =
                TerminalRunRpc
                    .run(
                        session,
                        argv = Optional.Value(listOf("sh", "-c", "printf '✍️!'; sleep 60")),
                    ).address
            while (true) {
                val text = TerminalReadRpc.read(session, terminal).text
                if ("✍️!" in text) break
                delay(20)
            }
        }

    @Test
    fun documentVersionEventConflictAndPersistence() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val value = Json.parseToJsonElement("""{"terminal":"t1","nested":[1,true,null]}""")
                    val firstTransport = LocalProcessTransport.start(core.transportConfig())
                    val first = HerdrSession.connect(firstTransport, framed = true)
                    try {
                        assertEquals(DocGetResult(JsonNull, 0u), DocGetRpc.get(first, "app"))
                        val events = Events.subscribe(first, docs = listOf("app"))
                        assertEquals(1uL, DocSetRpc.set(first, "app", value, 0u).version)
                        val event = assertIs<DocEvent>(events.receive())
                        assertEquals("app", event.name)
                        assertEquals(1uL, event.version)
                        assertTrue("terminal" !in event.params)
                        val failure =
                            assertFailsWith<RpcException> {
                                DocSetRpc.set(first, "app", JsonPrimitive("stale"), 0u)
                            }
                        assertEquals(
                            "conflict",
                            failure.data!!
                                .jsonObject
                                .getValue("kind")
                                .jsonPrimitive.content,
                        )
                        assertTrue(failure.message!!.contains("1"))
                        assertTrue(ServerRestartRpc.restart(first).stopped)
                        assertEquals(0, firstTransport.awaitExit())
                    } finally {
                        first.close()
                    }
                    val secondTransport = LocalProcessTransport.start(core.transportConfig())
                    val second = HerdrSession.connect(secondTransport, framed = true)
                    try {
                        assertEquals(DocGetResult(value, 1u), DocGetRpc.get(second, "app"))
                        assertEquals(2uL, DocSetRpc.set(second, "app", JsonNull, 1u).version)
                        assertEquals(DocGetResult(JsonNull, 2u), DocGetRpc.get(second, "app"))
                        assertTrue(ServerStopRpc.stop(second).stopped)
                        assertEquals(0, secondTransport.awaitExit())
                    } finally {
                        second.close()
                    }
                    val third = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                    try {
                        assertEquals(DocGetResult(JsonNull, 2u), DocGetRpc.get(third, "app"))
                    } finally {
                        third.close()
                    }
                }
            }
        }
    }

    @Test
    fun remoteDocumentRetainsOpaqueJsonAndMachineAttribution() =
        withPair { _, local, remote, _ ->
            MachineRenameRpc.rename(local, "rohan", "desktop")
            val events = Events.subscribe(local)
            val value = Json.parseToJsonElement("""{"terminal":"t1","parent":"t2","nested":{"address":"t3"}}""")
            val on = OptionalNullable.Value("desktop")
            assertEquals(1uL, DocSetRpc.set(local, "app", value, 0u, on).version)
            assertEquals(DocGetResult(value, 1u), DocGetRpc.get(local, "app", on))
            assertEquals(DocGetResult(value, 1u), DocGetRpc.get(remote, "app"))
            val event = assertIs<DocEvent>(events.receive())
            assertEquals("desktop", event.machine)
            assertEquals("app", event.name)
            assertEquals(1uL, event.version)
            assertEquals(DocGetResult(JsonNull, 0u), DocGetRpc.get(local, "app"))
        }

    @Test
    fun remoteDocumentMissedNotificationRequiresRefetch() =
        withPair { gate, local, remote, peer ->
            TerminalRunRpc.run(local, argv = Optional.Value(listOf("sleep", "100")))
            val events = Events.subscribe(local, docs = listOf("app"))
            val on = OptionalNullable.Value("rohan")
            assertEquals(1uL, DocSetRpc.set(local, "app", JsonPrimitive("before"), 0u, on).version)
            val initial = assertIs<DocEvent>(events.receive())
            assertEquals("app", initial.name)
            Files.createFile(gate)
            assertTrue(ServerRestartRpc.restart(remote).stopped)
            while (MachineListRpc
                    .list(local)
                    .machines
                    .single()
                    .state != "unreachable"
            ) {
                delay(20)
            }
            val restarted = HerdrSession.connect(LocalProcessTransport.start(peer.transportConfig()), framed = true)
            try {
                assertEquals(2uL, DocSetRpc.set(restarted, "app", JsonPrimitive("during gap"), 1u).version)
                Files.delete(gate)
                var missed: MissedNotification? = null
                while (missed == null) missed = events.receive() as? MissedNotification
                assertTrue(missed.seq >= initial.seq)
                assertTrue(missed.snapshot.terminals.isEmpty())
                while (MachineListRpc
                        .list(local)
                        .machines
                        .single()
                        .state != "connected"
                ) {
                    delay(20)
                }
                assertEquals(DocGetResult(JsonPrimitive("during gap"), 2u), DocGetRpc.get(local, "app", on))
            } finally {
                restarted.close()
            }
        }

    @Test
    fun lateViewerReceivesPaintThenLiveOutput() =
        withCore { session, core ->
            val script =
                """printf '\033[31mpainted-line\033[0m\npaint-ready'; """ +
                    "while [ ! -e '${core.scratch}/go' ]; do sleep 0.02; done; " +
                    """printf '\nlive-after-paint\n'; exec cat"""
            val terminal = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", script))).address
            while ("paint-ready" !in TerminalReadRpc.read(session, terminal).text) delay(20)
            val result = TerminalAttachRpc.attach(session, 80u, 24u, terminal, history = Optional.Value(3uL))
            val viewer = requireNotNull(session.stream(result.channel))
            val paint = viewer.readTextUntil("paint-ready")
            assertTrue("painted-line" in paint, paint)
            core.touch("go")
            assertTrue("live-after-paint" in viewer.readTextUntil("live-after-paint"))
        }

    @Test
    fun attachPaintThenLiveOutputAcrossAlternateScreen() =
        withCore { session, core ->
            val script =
                """printf 'primary-before\n\033[?1049h\033[Halternate-ready'; """ +
                    "while [ ! -e '${core.scratch}/go' ]; do sleep 0.02; done; " +
                    """printf '\033[?1049lprimary-after\n'; exec cat"""
            val terminal = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", script))).address
            while ("alternate-ready" !in TerminalReadRpc.read(session, terminal).text) delay(20)
            val result = TerminalAttachRpc.attach(session, 80u, 24u, terminal)
            val viewer = requireNotNull(session.stream(result.channel))
            val paint = viewer.readTextUntil("alternate-ready")
            assertTrue(paint.contains("alternate-ready"))
            core.touch("go")
            val live = viewer.readTextUntil("primary-after")
            assertTrue(live.contains("primary-after"))
        }

    @Test
    fun paintAfterProgramDisablesInputModes() =
        assertPaintAfterSequences(
            """printf '\033[?1000h\033[?1006h\033[?2004h\033[?1004h'""",
            """printf '\033[?1000l\033[?1006l\033[?2004l\033[?1004l'""",
        )

    @Test
    fun paintDuringAlternateScreenWithPrimaryAttributes() =
        assertPaintAfterSequences(
            """printf 'primary\n\033[31m\033[2;4r\033(0'""",
            """printf '\033[?1049h\033[0m\033(B\033[r\033[H'""",
        )

    @Test
    fun paintAfterLeavingAlternateScreen() =
        assertPaintAfterSequences(
            """printf 'primary\n\033[?47h\033[?1049hhidden'""",
            """printf '\033[?1049l'""",
        )

    private fun assertPaintAfterSequences(
        first: String,
        second: String,
    ) = withCore { session, core ->
        val script =
            "$first; $second; printf paint-marker; " +
                "while [ ! -e '${core.scratch}/go' ]; do sleep 0.02; done; " +
                "printf live-marker; exec cat"
        val terminal = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", script))).address
        while ("paint-marker" !in TerminalReadRpc.read(session, terminal).text) delay(20)
        val attach = TerminalAttachRpc.attach(session, 80u, 24u, terminal)
        val stream = requireNotNull(session.stream(attach.channel))
        assertTrue("paint-marker" in stream.readTextUntil("paint-marker"))
        core.touch("go")
        assertTrue("live-marker" in stream.readTextUntil("live-marker"))
    }

    @Test
    fun programStatusAndTitleReachSdkEvents() =
        withCore { session, core ->
            val script =
                "while [ ! -e '${core.scratch}/go' ]; do sleep 0.02; done; " +
                    """printf '\033]7501;state=working:app=claude-code:progress=40\033\\'; """ +
                    """printf '\033]2;hi\007'; exec cat"""
            val terminal = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", script))).address
            val events = Events.subscribe(session, terminal = terminal)
            core.touch("go")
            var status: StatusEvent? = null
            var title: TitleEvent? = null
            while (status == null || title == null) {
                when (val event = events.receive()) {
                    is StatusEvent -> if (event.status?.state == "working") status = event
                    is TitleEvent -> if (event.title == "hi") title = event
                    else -> Unit
                }
            }
            assertEquals(terminal, status.terminal)
            assertEquals(terminal, title.terminal)
            assertEquals(Optional.Value("claude-code"), status.status!!.app)
            assertEquals(OptionalNullable.Value(40u.toUByte()), status.status!!.progress)
        }

    @Test
    fun restoredKeptTerminalReadRetainsColoredText() = restoredKeptText(false)

    @Test
    fun restoredKeptTerminalReadRetainsPrimaryAndLastFrame() = restoredKeptText(true)

    private fun restoredKeptText(alternate: Boolean) {
        PinnedCoreFixture.start(mapOf("SHELL" to "/bin/sh", "HC_QUIET_MS" to "0")).use { core ->
            val config = Files.createDirectories(core.scratch.resolve("config/herdr-core")).resolve("config.toml")
            Files.writeString(config, "restore_screen = true\n")
            runBlocking {
                withTimeout(30_000) {
                    val session =
                        HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                    try {
                        val program =
                            if (alternate) {
                                """printf 'primary-marker\n\033[?1049h\033[Hlast-frame'; exec sleep 100"""
                            } else {
                                """printf 'first-line\n\033[38;2;255;0;0mred-marker\033[0m\n'; exec sleep 100"""
                            }
                        val run =
                            TerminalRunRpc.run(
                                session,
                                argv = Optional.Value(listOf("sh", "-c", program)),
                                keep = Optional.Value(true),
                            )
                        val marker = if (alternate) "last-frame" else "red-marker"
                        while (marker !in TerminalReadRpc.read(session, run.address).text) delay(20)
                        val old = assertIs<OptionalNullable.Value<UInt>>(run.pid).value
                        val server = ServerStatusRpc.status(session)
                        val holderInfo = assertIs<OptionalNullable.Value<HolderInfo>>(server.holder)
                        val holder = holderInfo.value.pid
                        assertTrue(ProcessHandle.of(holder.toLong()).orElseThrow().destroyForcibly())
                        while (true) {
                            val pid = TerminalGetRpc.get(session, run.address).pid
                            if (pid is OptionalNullable.Value && pid.value != old) break
                            delay(20)
                        }
                        var text: String
                        do {
                            text = TerminalReadRpc.read(session, run.address).text
                            if ("this is a new shell" !in text) delay(20)
                        } while ("this is a new shell" !in text)
                        if (alternate) {
                            assertTrue(text.contains("primary-marker"), text)
                            assertTrue(text.indexOf("primary-marker") < text.indexOf("last-frame"), text)
                        } else {
                            assertTrue(text.contains("first-line"), text)
                            assertTrue(text.indexOf("first-line") < text.indexOf("red-marker"), text)
                        }
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    private fun withPair(block: suspend (java.nio.file.Path, HerdrSession, HerdrSession, PinnedCoreFixture) -> Unit) {
        PinnedCoreFixture.start().use { peer ->
            PinnedCoreFixture.start(mapOf("HC_RECONNECT_MS" to "200")).use { desk ->
                val gate = desk.scratch.resolve("down")
                val bridge = desk.scratch.resolve("bridge")
                val config = peer.transportConfig()

                fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"
                val environment =
                    config.environment
                        .filterKeys {
                            it in
                                setOf(
                                    "HOME",
                                    "HC_SESSION",
                                    "XDG_RUNTIME_DIR",
                                    "XDG_STATE_HOME",
                                    "XDG_CONFIG_HOME",
                                    "PATH",
                                )
                        }.entries
                        .joinToString(" ") { (key, value) -> "$key=${quote(value)}" }
                Files.writeString(
                    bridge,
                    """#!/bin/sh
                    |test ! -e ${quote(gate.toString())} || exit 1
                    |cd ${quote(peer.scratch.toString())} || exit 1
                    |exec /usr/bin/env -i $environment ${quote(config.executable)} connect
                    |
                    """.trimMargin(),
                )
                Files.setPosixFilePermissions(bridge, PosixFilePermissions.fromString("rwx------"))
                runBlocking {
                    withTimeout(45_000) {
                        val remote = HerdrSession.connect(LocalProcessTransport.start(config), framed = true)
                        val local =
                            HerdrSession.connect(LocalProcessTransport.start(desk.transportConfig()), framed = true)
                        try {
                            MachineAddRpc.add(
                                local,
                                name = OptionalNullable.Value("rohan"),
                                via = OptionalNullable.Value(bridge.toString()),
                            )
                            while (MachineListRpc
                                    .list(local)
                                    .machines
                                    .single()
                                    .state != "connected"
                            ) {
                                delay(20)
                            }
                            block(gate, local, remote, peer)
                        } finally {
                            local.close()
                            remote.close()
                        }
                    }
                }
            }
        }
    }

    private fun withCore(block: suspend (HerdrSession, PinnedCoreFixture) -> Unit) {
        PinnedCoreFixture.start(mapOf("HC_FOREGROUND_MS" to "60000")).use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val session =
                        HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                    try {
                        block(session, core)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }
}
