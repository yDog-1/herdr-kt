package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.EventSubscription
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.LostEvent
import jp.ydog.herdr.kt.events.RestartedEvent
import jp.ydog.herdr.kt.rpc.generated.Children
import jp.ydog.herdr.kt.rpc.generated.HolderInfo
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerRestartRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStopRpc
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalInterruptRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeepRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeysRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.rpc.generated.WaitResult
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private typealias TransportSessionBlock<T> = suspend (HerdrSession, LocalProcessTransport) -> T

class PinnedCoreOfficialKeepLifecycleProofTest {
    @Test
    fun keptRunWaitReportsSignalLoss() =
        withCore {
            withSession { session ->
                val run =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("sh", "-c", "kill -9 \$\$")),
                        keep = Optional.Value(true),
                        wait = Optional.Value(true),
                        timeout = OptionalNullable.Value(5.0),
                    )
                val waited = assertIs<OptionalNullable.Value<WaitResult>>(run.wait).value
                assertTrue(waited.ended)
                assertEquals("exit", waited.reason)
                assertEquals(OptionalNullable.Value(9), waited.signal)
                val again =
                    TerminalWaitRpc.wait(
                        session,
                        terminal = OptionalNullable.Value(run.address),
                        timeout = OptionalNullable.Value(1.0),
                    )
                assertTrue(again.ended)
                assertEquals("exit", again.reason)
            }
        }

    @Test
    fun keptOrdinaryExitRemainsFinishedAfterStop() =
        withCore {
            val address =
                withSession { session ->
                    val run =
                        TerminalRunRpc.run(
                            session,
                            argv = Optional.Value(listOf("sh", "-c", "exit 1")),
                            keep = Optional.Value(true),
                            wait = Optional.Value(true),
                            timeout = OptionalNullable.Value(5.0),
                        )
                    val waited = assertIs<OptionalNullable.Value<WaitResult>>(run.wait).value
                    assertTrue(waited.ended)
                    assertEquals(OptionalNullable.Value(1), waited.exitCode)
                    assertTrue(ServerStopRpc.stop(session).stopped)
                    run.address
                }
            withSession { session ->
                val record = TerminalGetRpc.get(session, address)
                assertEquals("finished", record.state)
                assertEquals(OptionalNullable.Value(1), record.exitCode)
            }
        }

    @Test
    fun pendingSpawnRejectsInputAndKillRemainsFinal() =
        withCore(mapOf("HC_SPAWN_MS" to "500")) {
            withSession(framed = true) { session ->
                TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "100")))
                val holder = holderPid(session)
                signal(holder, "STOP")
                try {
                    assertFailsWith<RpcException> {
                        TerminalRunRpc.run(
                            session,
                            argv = Optional.Value(listOf("sleep", "100")),
                            keep = Optional.Value(true),
                        )
                    }
                    val address = "t2"
                    val pending = TerminalGetRpc.get(session, address)
                    assertEquals("live", pending.state)
                    assertEquals(OptionalNullable.Null, pending.pid)
                    assertEquals(OptionalNullable.Value("spawn_pending"), pending.reason)
                    assertUnavailable { TerminalSendRpc.send(session, address, "hello") }
                    assertUnavailable { TerminalKeysRpc.keys(session, terminal = address, keys = listOf("enter")) }
                    assertUnavailable { TerminalInterruptRpc.interrupt(session, address) }
                    assertUnavailable { TerminalAttachRpc.attach(session, 80u, 24u, address) }
                    val killed = TerminalKillRpc.kill(session, address)
                    assertEquals("finished", killed.state)
                    assertEquals(OptionalNullable.Value("killed"), killed.reason)
                } finally {
                    signal(holder, "CONT")
                }
                TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "100")))
                assertEquals(OptionalNullable.Value("killed"), TerminalGetRpc.get(session, "t2").reason)
            }
        }

    @Test
    fun keptExitTogglesKillAndDefaultShell() =
        withCore {
            withSession { session ->
                val exited =
                    TerminalRunRpc
                        .run(
                            session,
                            argv = Optional.Value(listOf("sh", "-c", "exit 3")),
                            keep = Optional.Value(true),
                            wait = Optional.Value(true),
                        )
                assertTrue(assertIs<OptionalNullable.Value<WaitResult>>(exited.wait).value.ended)
                assertEquals(OptionalNullable.Value("exited"), TerminalGetRpc.get(session, exited.address).reason)
                val running = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "100"))).address
                assertEquals(Optional.Value(true), TerminalKeepRpc.keep(session, keep = true, terminal = running).keep)
                val keepOff = TerminalKeepRpc.keep(session, keep = false, terminal = running)
                assertEquals(Optional.Value(false), keepOff.keep)
                assertEquals(Optional.Value(true), TerminalKeepRpc.keep(session, keep = true, terminal = running).keep)
                assertEquals(OptionalNullable.Value("killed"), TerminalKillRpc.kill(session, running).reason)
                val shell = TerminalRunRpc.run(session, keep = Optional.Value(true))
                val record = TerminalGetRpc.get(session, shell.address)
                assertEquals(Optional.Value(true), record.keep)
                assertTrue(assertIs<OptionalNullable.Value<UInt>>(record.pid).value > 0u)
                TerminalKillRpc.kill(session, shell.address)
            }
        }

    @Test
    fun holderLossRestartsKeptTerminalInLastDirectory() =
        withCore(
            mapOf(
                "SHELL" to "/bin/sh",
                "HC_FOREGROUND_MS" to "30",
                "HC_QUIET_MS" to "0",
                "HC_KEEP_TEST" to "preserved",
                "TERM" to "vt100",
                "TERM_PROGRAM" to "keep-test",
                "COLORTERM" to "",
                "TERM_PROGRAM_VERSION" to "1",
            ),
        ) {
            val folder = Files.createDirectory(scratch.resolve("last")).toRealPath().toString()
            withSession(framed = true) { session ->
                val run =
                    TerminalRunRpc
                        .run(
                            session,
                            argv = Optional.Value(listOf("sh", "-c", "cd $folder; exec sleep 100")),
                            keep = Optional.Value(true),
                            name = OptionalNullable.Value("kept"),
                            env = Optional.Value(mapOf("HC_KEEP_TEST" to "preserved")),
                        )
                val address = run.address
                val oldPid = assertIs<OptionalNullable.Value<UInt>>(run.pid).value
                withTimeout(10_000) {
                    while (true) {
                        val foreground = TerminalGetRpc.get(session, address).foreground as? OptionalNullable.Value
                        if (foreground?.value?.cwd == folder) break
                        delay(20)
                    }
                }
                val events = Events.subscribe(session, terminal = address)
                val attached = TerminalAttachRpc.attach(session, 91u, 29u, address)
                val stream = assertNotNull(session.stream(attached.channel))
                val holder = holderPid(session)
                signal(holder, "KILL")
                var restarted: RestartedEvent? = null
                while (restarted == null) restarted = events.receive() as? RestartedEvent
                val record = restarted.record
                assertEquals(address, record.address)
                assertEquals("live", record.state)
                assertNotEquals(oldPid, assertIs<OptionalNullable.Value<UInt>>(record.pid).value)
                assertEquals(folder, record.cwd)
                assertEquals(OptionalNullable.Value("kept"), record.name)
                assertEquals(Optional.Value("ghostty 1.3.2-dev"), record.identity)
                assertEquals(91u.toUShort(), record.cols)
                assertEquals(29u.toUShort(), record.rows)
                var closed: ChannelEvent.Closed? = null
                while (closed == null) closed = stream.receive() as? ChannelEvent.Closed
                assertEquals("holder_lost", closed.reason?.reason)
                assertRestoredEnvironment(session, address)
                assertEquals(1, TerminalListRpc.list(session).terminals.size)
            }
        }

    @Test
    fun childrenWaitsEndWhenKeptChildIsLost() =
        withCore(mapOf("SHELL" to "/bin/sh")) {
            withSession(framed = true) { session ->
                val parent = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "100"))).address
                val child =
                    TerminalRunRpc
                        .run(
                            session,
                            argv = Optional.Value(listOf("sleep", "100")),
                            keep = Optional.Value(true),
                            parent = OptionalNullable.Value(parent),
                        )
                val events = Events.subscribe(session, terminal = child.address)
                signal(assertIs<OptionalNullable.Value<UInt>>(child.pid).value, "TERM")
                awaitLost(events)
                for (mode in listOf(Children.Any, Children.All)) {
                    val waited =
                        TerminalWaitRpc
                            .wait(
                                session,
                                terminal = OptionalNullable.Value(parent),
                                caller = OptionalNullable.Value(parent),
                                children = OptionalNullable.Value(mode),
                                timeout = OptionalNullable.Value(1.0),
                            )
                    assertTrue(waited.ended)
                    assertEquals("exit", waited.children.single().reason)
                }
            }
        }

    @Test
    fun keepOffFinishesLostTerminal() =
        withCore {
            val config = Files.createDirectories(scratch.resolve("config/herdr-core"))
            Files.writeString(config.resolve("config.toml"), "shell = []\n")
            withSession(framed = true) { session ->
                val run =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("sleep", "100")),
                        keep = Optional.Value(true),
                    )
                val events = Events.subscribe(session, terminal = run.address)
                val holder = holderPid(session)
                signal(holder, "KILL")
                awaitLost(events)
                val lost = TerminalGetRpc.get(session, run.address)
                assertEquals(OptionalNullable.Null, lost.pid)
                val finished = TerminalKeepRpc.keep(session, keep = false, terminal = run.address)
                assertEquals("finished", finished.state)
                assertEquals(OptionalNullable.Value("holder_lost"), finished.reason)
            }
        }

    @Test
    fun failedRecoveryRetriesAndRemovesOnKill() =
        withCore(mapOf("HC_FOREGROUND_MS" to "60000")) {
            val shell = scratch.resolve("replacement-shell")
            val config = Files.createDirectories(scratch.resolve("config/herdr-core"))
            Files.writeString(config.resolve("config.toml"), """shell = ["$shell"]""" + "\n")
            val sessionName = transportConfig().environment.getValue("HC_SESSION")
            val holderLog = scratch.resolve("state/herdr-core/$sessionName/holder.log")
            withSession(framed = true) { session ->
                val run =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("sleep", "100")),
                        keep = Optional.Value(true),
                        rm = Optional.Value(true),
                    )
                val events = Events.subscribe(session, terminal = run.address)
                signal(holderPid(session), "KILL")
                awaitLost(events)
                withTimeout(15_000) {
                    val failure = "holder: ${run.address}: cannot start"
                    while (!Files.exists(holderLog) || !Files.readString(holderLog).contains(failure)) {
                        delay(20)
                    }
                }
                val pending = TerminalGetRpc.get(session, run.address)
                assertEquals("live", pending.state)
                assertEquals(OptionalNullable.Null, pending.finishedMs)
                assertEquals(OptionalNullable.Null, pending.pid)
                Files.writeString(shell, "#!/bin/sh\nexec /bin/sh\n")
                Files.setPosixFilePermissions(shell, PosixFilePermissions.fromString("rwx------"))
                withTimeout(30_000) {
                    while (TerminalGetRpc.get(session, run.address).pid !is OptionalNullable.Value) delay(20)
                }
                val recovered = TerminalGetRpc.get(session, run.address)
                assertEquals(OptionalNullable.Null, recovered.reason)
                assertEquals(1, TerminalListRpc.list(session).terminals.size)
                assertFailsWith<RpcException> { TerminalKillRpc.kill(session, run.address) }
                val gone = assertFailsWith<RpcException> { TerminalGetRpc.get(session, run.address) }
                assertEquals(
                    "not_found",
                    gone.data!!
                        .jsonObject
                        .getValue("kind")
                        .jsonPrimitive.content,
                )
            }
        }

    @Test
    fun keepOffAfterObservedRecoverySpawnFailureFinishes() =
        withCore(mapOf("HC_FOREGROUND_MS" to "60000")) {
            val shell = scratch.resolve("missing-replacement-shell")
            val config = Files.createDirectories(scratch.resolve("config/herdr-core"))
            Files.writeString(config.resolve("config.toml"), """shell = ["$shell"]""" + "\n")
            val sessionName = transportConfig().environment.getValue("HC_SESSION")
            val holderLog = scratch.resolve("state/herdr-core/$sessionName/holder.log")
            withSession(framed = true) { session ->
                val run =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("sleep", "100")),
                        keep = Optional.Value(true),
                    )
                val events = Events.subscribe(session, terminal = run.address)
                signal(holderPid(session), "KILL")
                awaitLost(events)
                val marker = "holder: ${run.address}: cannot start"
                withTimeout(15_000) {
                    while (!Files.exists(holderLog) || !Files.readString(holderLog).contains(marker)) delay(20)
                }
                TerminalKeepRpc.keep(session, keep = false, terminal = run.address)
                val record = awaitRecord(session, run.address) { it.state == "finished" }
                assertEquals("finished", record.state)
                assertEquals(Optional.Value(false), record.keep)
            }
        }

    @Test
    fun signalLossRefusesInputUntilReplacementAndUnkeptSignalFinishes() =
        withCore(mapOf("HC_FOREGROUND_MS" to "60000")) {
            val shell = scratch.resolve("signal-shell")
            val config = Files.createDirectories(scratch.resolve("config/herdr-core"))
            Files.writeString(config.resolve("config.toml"), """shell = ["$shell"]""" + "\n")
            val sessionName = transportConfig().environment.getValue("HC_SESSION")
            val holderLog = scratch.resolve("state/herdr-core/$sessionName/holder.log")
            withSession(framed = true) { session ->
                val kept =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("sleep", "100")),
                        keep = Optional.Value(true),
                    )
                val oldPid = assertIs<OptionalNullable.Value<UInt>>(kept.pid).value
                val events = Events.subscribe(session, terminal = kept.address)
                signal(oldPid, "TERM")
                var lost = events.receive()
                while (lost !is LostEvent) lost = events.receive()
                assertEquals("signaled", lost.reason)
                withTimeout(15_000) {
                    val failure = "holder: ${kept.address}: cannot start"
                    while (!Files.exists(holderLog) || !Files.readString(holderLog).contains(failure)) delay(20)
                }
                assertPendingInput(session, kept.address)
                Files.writeString(shell, "#!/bin/sh\nexec /bin/sh\n")
                Files.setPosixFilePermissions(shell, PosixFilePermissions.fromString("rwx------"))
                val replacement = awaitRecord(session, kept.address) { it.pid is OptionalNullable.Value }
                assertNotEquals(oldPid, assertIs<OptionalNullable.Value<UInt>>(replacement.pid).value)
                val ordinary = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "100")))
                signal(assertIs<OptionalNullable.Value<UInt>>(ordinary.pid).value, "TERM")
                val finished = awaitRecord(session, ordinary.address) { it.state == "finished" }
                assertEquals(OptionalNullable.Value("exited"), finished.reason)
            }
        }

    @Test
    fun stoppedKeptTerminalReturnsAtNextStart() =
        withCore(mapOf("SHELL" to "/bin/sh")) {
            val transport = LocalProcessTransport.start(transportConfig())
            val session = HerdrSession.connect(transport)
            val address =
                try {
                    val run =
                        TerminalRunRpc.run(
                            session,
                            argv = Optional.Value(listOf("sleep", "100")),
                            keep = Optional.Value(true),
                        )
                    assertTrue(ServerStopRpc.stop(session).stopped)
                    assertEquals(0, transport.awaitExit())
                    run.address
                } finally {
                    session.close()
                }
            withSession { fresh ->
                val record = awaitRecord(fresh, address) { it.state == "live" && it.pid is OptionalNullable.Value }
                assertEquals("live", record.state)
                assertTrue(assertIs<OptionalNullable.Value<UInt>>(record.pid).value > 0u)
            }
        }

    @Test
    fun timedOutKeptSpawnRemainsClaimedUntilHolderAnswers() =
        withCore(mapOf("HC_SPAWN_MS" to "500")) {
            withSession(framed = true) { session ->
                TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "100")))
                val holder = holderPid(session)
                signal(holder, "STOP")
                try {
                    assertFailsWith<RpcException> {
                        TerminalRunRpc.run(
                            session,
                            argv = Optional.Value(listOf("sleep", "100")),
                            keep = Optional.Value(true),
                        )
                    }
                    val pending = TerminalGetRpc.get(session, "t2")
                    assertEquals("live", pending.state)
                    assertEquals(OptionalNullable.Null, pending.pid)
                    assertEquals(OptionalNullable.Value("spawn_pending"), pending.reason)
                    assertPendingInput(session, "t2")
                } finally {
                    signal(holder, "CONT")
                }
                val spawned = awaitRecord(session, "t2") { it.pid is OptionalNullable.Value }
                assertEquals("live", spawned.state)
                TerminalKillRpc.kill(session, "t2")
            }
        }

    @Test
    fun lateFailedSpawnHonorsKeepOn() = lateFailedSpawn(keep = true)

    @Test
    fun lateFailedSpawnHonorsKeepOff() = lateFailedSpawn(keep = false)

    private fun lateFailedSpawn(keep: Boolean) =
        withCore(mapOf("HC_SPAWN_MS" to "500", "SHELL" to "/bin/sh")) {
            withSession(framed = true) { session ->
                TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "100")))
                val holder = holderPid(session)
                signal(holder, "STOP")
                try {
                    assertFailsWith<RpcException> {
                        TerminalRunRpc.run(
                            session,
                            argv = Optional.Value(listOf("/no/such/keep-program")),
                            keep = Optional.Value(true),
                        )
                    }
                    val pending = TerminalGetRpc.get(session, "t2")
                    assertEquals(OptionalNullable.Value("spawn_pending"), pending.reason)
                    if (!keep) TerminalKeepRpc.keep(session, keep = false, terminal = "t2")
                } finally {
                    signal(holder, "CONT")
                }
                val record =
                    awaitRecord(session, "t2") {
                        if (keep) it.pid is OptionalNullable.Value else it.state == "finished"
                    }
                assertEquals(Optional.Value(keep), record.keep)
                if (keep) assertEquals("live", record.state) else assertEquals("finished", record.state)
            }
        }

    @Test
    fun coreCrashAdoptsHolderThenRecoversAfterBothAreLost() =
        withCore(mapOf("HC_QUIET_MS" to "0")) {
            val config = Files.createDirectories(scratch.resolve("config/herdr-core"))
            val shell = """shell = ["/bin/sh", "-c", "echo configured-restore; exec /bin/sh"]"""
            Files.writeString(config.resolve("config.toml"), shell)
            val (address, oldPid) =
                withTransportSession { session, transport ->
                    val run =
                        TerminalRunRpc.run(
                            session,
                            argv = Optional.Value(listOf("sleep", "100")),
                            keep = Optional.Value(true),
                        )
                    val old = assertIs<OptionalNullable.Value<UInt>>(run.pid).value
                    signal(ServerStatusRpc.status(session).pid, "KILL")
                    transport.awaitExit()
                    run.address to old
                }
            withTransportSession { session, transport ->
                assertEquals(OptionalNullable.Value(oldPid), TerminalGetRpc.get(session, address).pid)
                val status = ServerStatusRpc.status(session)
                val holder = assertIs<OptionalNullable.Value<HolderInfo>>(status.holder).value.pid
                signal(status.pid, "KILL")
                signal(holder, "KILL")
                transport.awaitExit()
            }
            withSession { session ->
                val record = awaitNewPid(session, address, oldPid)
                assertEquals("live", record.state)
                withTimeout(10_000) {
                    while (!TerminalReadRpc.read(session, address).text.contains("configured-restore")) delay(20)
                }
            }
        }

    @Test
    fun recoveryRefreshesBaseEnvironmentAndRetainsOverrides() =
        withCore(mapOf("SHELL" to "/bin/sh", "HC_QUIET_MS" to "0")) {
            startServerWithEnvironment(mapOf("HC_KEEP_BASE" to "old-secret"))
            val address =
                withTransportSession { session, transport ->
                    val run =
                        TerminalRunRpc.run(
                            session,
                            argv = Optional.Value(listOf("sleep", "100")),
                            keep = Optional.Value(true),
                            env = Optional.Value(mapOf("HC_KEEP_OVERRIDE" to "saved", "TERM" to "vt100")),
                        )
                    assertTrue(ServerStopRpc.stop(session).stopped)
                    assertEquals(0, transport.awaitExit())
                    run.address
                }
            startServerWithEnvironment(mapOf("HC_KEEP_BASE" to "fresh"))
            withSession { session ->
                awaitRecord(session, address) { it.pid is OptionalNullable.Value }
                val command = $$"""printf 'recovery:%s:%s:%s\n' "$HC_KEEP_BASE" "$HC_KEEP_OVERRIDE" "$TERM""""
                TerminalSendRpc.send(session, address, command)
                withTimeout(10_000) {
                    awaitText(session, address, "recovery:fresh:saved:vt100")
                }
            }
        }
}

class PinnedCoreOfficialKeepScreenProofTest {
    @Test
    fun savedScreenIsNotReplayedAfterAnUnsavedLoss() =
        withCore(mapOf("SHELL" to "/bin/sh", "HC_QUIET_MS" to "0")) {
            val config = Files.createDirectories(scratch.resolve("config/herdr-core")).resolve("config.toml")
            Files.writeString(config, "restore_screen = true\n")
            val address =
                withTransportSession { session, transport ->
                    val run =
                        TerminalRunRpc.run(
                            session,
                            argv = Optional.Value(listOf("sh", "-c", "printf 'before-the-update\\n'; exec sleep 100")),
                            keep = Optional.Value(true),
                        )
                    awaitText(session, run.address, "before-the-update")
                    assertTrue(ServerRestartRpc.restart(session).stopped)
                    assertEquals(0, transport.awaitExit())
                    run.address
                }
            val old =
                withTransportSession { session, transport ->
                    val record = TerminalGetRpc.get(session, address)
                    assertEquals("exact", record.screen)
                    val pid = assertIs<OptionalNullable.Value<UInt>>(record.pid).value
                    val status = ServerStatusRpc.status(session)
                    signal(status.pid, "KILL")
                    signal(assertIs<OptionalNullable.Value<HolderInfo>>(status.holder).value.pid, "KILL")
                    transport.awaitExit()
                    pid
                }
            withSession { session ->
                awaitNewPid(session, address, old)
                TerminalSendRpc.send(session, address, "echo after-\$((1+1))")
                val output = awaitText(session, address, "after-2")
                assertTrue(!output.contains("before-the-update"), output)
            }
        }

    @Test
    fun restoredScreenFollowsHolderLoss() = screenAfterHolderLoss(true)

    @Test
    fun defaultScreenIsNotReplayedAfterEnablingRestore() = screenAfterHolderLoss(null)

    @Test
    fun disabledScreenIsNotReplayedAfterEnablingRestore() = screenAfterHolderLoss(false)

    @Test
    fun restoredScreenFollowsSimulatedReboot() = screenAfterSimulatedReboot(true)

    @Test
    fun defaultScreenAfterSimulatedRebootIsNotReplayed() = screenAfterSimulatedReboot(null)

    @Test
    fun disabledScreenAfterSimulatedRebootIsNotReplayed() = screenAfterSimulatedReboot(false)

    private fun screenAfterSimulatedReboot(setting: Boolean?) =
        withCore(mapOf("SHELL" to "/bin/sh", "HC_QUIET_MS" to "0")) {
            val config = Files.createDirectories(scratch.resolve("config/herdr-core")).resolve("config.toml")
            if (setting != null) Files.writeString(config, "restore_screen = $setting\n")
            val (address, old) =
                withTransportSession { session, transport ->
                    val run =
                        TerminalRunRpc.run(
                            session,
                            argv = Optional.Value(listOf("sh", "-c", "printf 'left-on-screen\\n'; exec sleep 100")),
                            keep = Optional.Value(true),
                        )
                    awaitText(session, run.address, "left-on-screen")
                    val oldPid = assertIs<OptionalNullable.Value<UInt>>(run.pid).value
                    val status = ServerStatusRpc.status(session)
                    val holder = assertIs<OptionalNullable.Value<HolderInfo>>(status.holder).value.pid
                    signal(status.pid, "TERM")
                    transport.awaitExit()
                    signal(holder, "KILL")
                    run.address to oldPid
                }
            val again =
                withTransportSession { session, transport ->
                    awaitNewPid(session, address, old)
                    TerminalSendRpc.send(session, address, "echo after-\$((1+1))")
                    val output = awaitText(session, address, "after-2")
                    if (setting == true) {
                        assertTrue(output.indexOf("left-on-screen") >= 0)
                        assertTrue(output.indexOf("left-on-screen") < output.indexOf("this is a new shell"))
                        assertTrue(output.indexOf("this is a new shell") < output.indexOf("after-2"))
                        assertEquals(1, output.split("left-on-screen").size - 1)
                        assertEquals(1, output.split("this is a new shell").size - 1)
                        null
                    } else {
                        assertTrue(!output.contains("left-on-screen") && !output.contains("this is a new shell"))
                        Files.writeString(config, "restore_screen = true\n")
                        val record = TerminalGetRpc.get(session, address)
                        val previous = assertIs<OptionalNullable.Value<UInt>>(record.pid).value
                        val status = ServerStatusRpc.status(session)
                        signal(status.pid, "KILL")
                        signal(assertIs<OptionalNullable.Value<HolderInfo>>(status.holder).value.pid, "KILL")
                        transport.awaitExit()
                        previous
                    }
                }
            if (again != null) {
                withSession { session ->
                    awaitNewPid(session, address, again)
                    TerminalSendRpc.send(session, address, "echo after-\$((2+1))")
                    val output = awaitText(session, address, "after-3")
                    assertTrue(!output.contains("left-on-screen") && !output.contains("this is a new shell"))
                }
            }
        }

    private fun screenAfterHolderLoss(setting: Boolean?) =
        withCore(mapOf("SHELL" to "/bin/sh", "HC_QUIET_MS" to "0")) {
            val config = Files.createDirectories(scratch.resolve("config/herdr-core")).resolve("config.toml")
            if (setting != null) Files.writeString(config, "restore_screen = $setting\n")
            val again =
                withTransportSession { session, transport ->
                    val run =
                        TerminalRunRpc.run(
                            session,
                            argv = Optional.Value(listOf("sh", "-c", "printf 'left-on-screen\\n'; exec sleep 100")),
                            keep = Optional.Value(true),
                        )
                    awaitText(session, run.address, "left-on-screen")
                    val old = assertIs<OptionalNullable.Value<UInt>>(run.pid).value
                    signal(holderPid(session), "KILL")
                    awaitNewPid(session, run.address, old)
                    TerminalSendRpc.send(session, run.address, "echo after-\$((1+1))")
                    val output = awaitText(session, run.address, "after-2")
                    if (setting == true) {
                        assertTrue(output.indexOf("left-on-screen") >= 0)
                        assertTrue(output.indexOf("left-on-screen") < output.indexOf("this is a new shell"))
                        assertTrue(output.indexOf("this is a new shell") < output.indexOf("after-2"))
                        assertEquals(1, output.split("left-on-screen").size - 1)
                        assertEquals(1, output.split("this is a new shell").size - 1)
                        null
                    } else {
                        assertTrue(!output.contains("left-on-screen") && !output.contains("this is a new shell"))
                        Files.writeString(config, "restore_screen = true\n")
                        val record = TerminalGetRpc.get(session, run.address)
                        val previous = assertIs<OptionalNullable.Value<UInt>>(record.pid).value
                        val status = ServerStatusRpc.status(session)
                        signal(status.pid, "KILL")
                        signal(assertIs<OptionalNullable.Value<HolderInfo>>(status.holder).value.pid, "KILL")
                        transport.awaitExit()
                        run.address to previous
                    }
                }
            if (again != null) {
                withSession { session ->
                    val (address, previous) = again
                    awaitNewPid(session, address, previous)
                    TerminalSendRpc.send(session, address, "echo after-\$((2+1))")
                    val output = awaitText(session, address, "after-3")
                    assertTrue(!output.contains("left-on-screen") && !output.contains("this is a new shell"))
                }
            }
        }
}

private suspend fun assertUnavailable(block: suspend () -> Unit) {
    val error = assertFailsWith<RpcException> { block() }
    assertEquals(
        "unavailable",
        error.data!!
            .jsonObject
            .getValue("kind")
            .jsonPrimitive.content,
    )
    assertTrue(error.message.contains("lost, waiting for its new shell"))
}

private suspend fun awaitText(
    session: HerdrSession,
    address: String,
    text: String,
): String =
    withTimeout(15_000) {
        while (true) {
            val output = TerminalReadRpc.read(session, address).text
            if (output.contains(text)) return@withTimeout output
            delay(20)
        }
        error("unreachable")
    }

private fun PinnedCoreFixture.startServerWithEnvironment(extra: Map<String, String>) {
    val config = transportConfig()
    val builder = ProcessBuilder(config.executable, "server", "start")
    builder.environment().clear()
    builder.environment().putAll(config.environment + extra)
    builder.redirectErrorStream(true)
    val process = builder.start()
    check(process.waitFor(20, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        "server start timed out"
    }
    check(process.exitValue() == 0) { process.inputStream.bufferedReader().readText() }
}

private suspend fun <T> PinnedCoreFixture.withTransportSession(block: TransportSessionBlock<T>): T {
    val transport = LocalProcessTransport.start(transportConfig())
    val session = HerdrSession.connect(transport)
    return try {
        block(session, transport)
    } finally {
        session.close()
    }
}

private suspend fun assertPendingInput(
    session: HerdrSession,
    address: String,
) {
    assertUnavailable { TerminalSendRpc.send(session, address, "hello") }
    assertUnavailable { TerminalKeysRpc.keys(session, terminal = address, keys = listOf("enter")) }
    assertUnavailable { TerminalInterruptRpc.interrupt(session, address) }
    assertUnavailable { TerminalAttachRpc.attach(session, 80u, 24u, address) }
}

private suspend fun awaitRecord(
    session: HerdrSession,
    address: String,
    accept: (Terminal) -> Boolean,
): Terminal =
    withTimeout(30_000) {
        while (true) {
            val record = TerminalGetRpc.get(session, address)
            if (accept(record)) return@withTimeout record
            delay(20)
        }
        error("unreachable")
    }

private suspend fun awaitNewPid(
    session: HerdrSession,
    address: String,
    old: UInt,
): Terminal {
    val oldPid = OptionalNullable.Value(old)
    return awaitRecord(session, address) { it.pid is OptionalNullable.Value && it.pid != oldPid }
}

private suspend fun holderPid(session: HerdrSession): UInt =
    assertIs<OptionalNullable.Value<HolderInfo>>(ServerStatusRpc.status(session).holder).value.pid

private suspend fun awaitLost(events: EventSubscription) {
    do {
        val event = events.receive()
    } while (event !is LostEvent)
}

private suspend fun assertRestoredEnvironment(
    session: HerdrSession,
    address: String,
) {
    val command =
        $$"""printf 'kept-env:%s:%s:%s:%s:%s\n' "$TERM" "$COLORTERM" "$TERM_PROGRAM" """ +
            $$""""${TERM_PROGRAM_VERSION-}" "$HC_KEEP_TEST""""
    TerminalSendRpc.send(session, address, command)
    withTimeout(10_000) {
        while (!TerminalReadRpc.read(session, address).text.contains(
                "kept-env:xterm-256color:truecolor:ghostty:1.3.2-dev:preserved",
            )
        ) {
            delay(20)
        }
    }
}

private fun signal(
    pid: UInt,
    name: String,
) {
    val process = ProcessBuilder("kill", "-$name", pid.toString()).start()
    check(process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0) { "kill -$name $pid failed" }
}

private fun withCore(
    environment: Map<String, String> = emptyMap(),
    block: suspend PinnedCoreFixture.() -> Unit,
) {
    PinnedCoreFixture.start(environment).use { core ->
        runBlocking { withTimeout(60_000) { core.block() } }
    }
}

private suspend fun <T> PinnedCoreFixture.withSession(
    framed: Boolean = false,
    block: suspend (HerdrSession) -> T,
): T {
    val session = HerdrSession.connect(LocalProcessTransport.start(transportConfig()), framed = framed)
    return try {
        block(session)
    } finally {
        session.close()
    }
}
