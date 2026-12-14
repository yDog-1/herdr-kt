package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.CreatedEvent
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.FinishedEvent
import jp.ydog.herdr.kt.events.StatusEvent
import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.Status
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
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
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PinnedCoreRemoteReleaseTest {
    @Test
    fun remoteTerminalsBehaveLikeLocalTerminals() =
        withPeers { local, peer, remote ->
            val here = TerminalRunRpc.run(local, argv = Optional.Value(listOf("sleep", "100")))
            val there =
                TerminalRunRpc.run(
                    local,
                    argv = Optional.Value(listOf("sh", "-c", "pwd; while read l; do echo got-\$l; done")),
                    name = OptionalNullable.Value("echo"),
                    on = OptionalNullable.Value("rohan"),
                )
            assertEquals("rohan/t1", there.address)
            assertEquals(listOf("t1"), TerminalListRpc.list(remote).terminals.map { it.address })
            assertEquals(
                setOf(here.address, there.address),
                TerminalListRpc
                    .list(local)
                    .terminals
                    .map { it.address }
                    .toSet(),
            )
            assertEquals(OptionalNullable.Value("echo"), TerminalGetRpc.get(local, there.address).name)
            awaitText(local, there.address, peer.scratch.toString())
            TerminalSendRpc.send(local, "rohan/echo", "hello")
            awaitText(local, "rohan/echo", "got-hello")
            val done =
                TerminalRunRpc.run(
                    local,
                    argv = Optional.Value(listOf("sh", "-c", "sleep 0.3; exit 3")),
                    on = OptionalNullable.Value("rohan"),
                )
            val waited = TerminalWaitRpc.wait(local, terminal = OptionalNullable.Value(done.address))
            assertEquals(done.address, waited.terminal)
            assertEquals(OptionalNullable.Value(3), waited.exitCode)
            assertEquals("finished", TerminalKillRpc.kill(local, there.address).state)
            assertEquals(there.address, TerminalRmRpc.rm(local, there.address).removed)
            val failure = assertFailsWith<RpcException> { TerminalReadRpc.read(local, "nope/t1") }
            assertEquals(
                "machine_unknown",
                failure.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
        }

    @Test
    fun remoteEventsAndSnapshotCarryRemoteIdentity() =
        withPeers { local, peer, remote ->
            val all = Events.subscribe(local)
            val body =
                """r(){ printf '\033]7501;%s\033\\' "${'$'}1"; }; """ +
                    "r state=working; while [ ! -e '${peer.scratch}/go' ]; do sleep 0.02; done; r state=idle; sleep 100"
            val run =
                TerminalRunRpc.run(
                    local,
                    argv = Optional.Value(listOf("sh", "-c", body)),
                    on = OptionalNullable.Value("rohan"),
                )
            val created =
                withTimeout(15_000) {
                    while (true) {
                        val event = all.receive()
                        if (event is CreatedEvent && event.terminal == run.address) return@withTimeout event
                    }
                    error("unreachable")
                }
            assertEquals(run.address, created.record.address)
            peer.touch("go")
            val idle =
                withTimeout(15_000) {
                    while (true) {
                        val event = all.receive()
                        if (event is StatusEvent && event.terminal == run.address && event.status?.state == "idle") {
                            return@withTimeout event
                        }
                    }
                    error("unreachable")
                }
            assertTrue(idle.seq > created.seq)
            val one = Events.subscribe(local, terminal = run.address)
            val snapshot = one.snapshot.terminals.single()
            assertEquals("idle", assertIs<OptionalNullable.Value<Status>>(snapshot.status).value.state)
            val remoteRecord = TerminalGetRpc.get(remote, run.address.substringAfter('/'))
            assertIs<OptionalNullable.Value<ULong>>(remoteRecord.statusMs)
            assertEquals(remoteRecord.statusMs, snapshot.statusMs)
            TerminalKillRpc.kill(local, run.address)
            withTimeout(15_000) {
                while (true) {
                    val event = one.receive()
                    if (event is FinishedEvent && event.terminal == run.address) break
                }
            }
            one.close()
            all.close()
        }

    private suspend fun awaitText(
        session: HerdrSession,
        address: String,
        expected: String,
    ) {
        withTimeout(15_000) {
            while (!TerminalReadRpc.read(session, address).text.contains(expected)) delay(20)
        }
    }

    private fun withPeers(test: suspend (HerdrSession, PinnedCoreFixture, HerdrSession) -> Unit) {
        PinnedCoreFixture.start().use { peer ->
            peer.connect()
            PinnedCoreFixture.start(mapOf("HC_QUIET_MS" to "0", "HC_RECONNECT_MS" to "200")).use { core ->
                val config = peer.transportConfig()
                val script = core.scratch.resolve("peer-route")
                val exports =
                    listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
                        .joinToString("\n") { "export $it='${config.environment.getValue(it)}'" }
                Files
                    .writeString(
                        script,
                        """#!/bin/sh
                            |$exports
                            |cd '${config.environment.getValue("HOME")}'
                            |exec '${config.executable}' connect
                            |
                        """.trimMargin(),
                    )
                Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"))
                runBlocking {
                    withTimeout(60_000) {
                        val local =
                            HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                        val remote = HerdrSession.connect(LocalProcessTransport.start(peer.transportConfig()))
                        try {
                            MachineAddRpc.add(
                                local,
                                name = OptionalNullable.Value("rohan"),
                                via = OptionalNullable.Value(script.toString()),
                            )
                            MachineConnectRpc.connect(local, "rohan")
                            test(local, peer, remote)
                        } finally {
                            local.close()
                            remote.close()
                        }
                    }
                }
            }
        }
    }
}
