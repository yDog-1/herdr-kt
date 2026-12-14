package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.DocEvent
import jp.ydog.herdr.kt.events.EventSubscription
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.MissedNotification
import jp.ydog.herdr.kt.rpc.generated.DocGetResult
import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PinnedCoreFramedMissedProofTest {
    @Test
    fun peerEstablishmentRefreshesSnapshotsAndDocumentReaders() {
        PinnedCoreFixture.start().use { peer ->
            peer.connect()
            PinnedCoreFixture.start(mapOf("HC_QUIET_MS" to "0", "HC_RECONNECT_MS" to "200")).use { core ->
                val script = peerRoute(core, peer)
                runBlocking {
                    withTimeout(60_000) {
                        val local =
                            HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                        val remote = HerdrSession.connect(LocalProcessTransport.start(peer.transportConfig()))
                        try {
                            DocSetRpc.set(remote, "app.state", JsonPrimitive("before"), 0u)
                            val all = Events.subscribe(local)
                            val docs = Events.subscribe(local, docs = listOf("app.*"))
                            assertTrue(all.snapshot.terminals.isEmpty())
                            assertTrue(docs.snapshot.terminals.isEmpty())
                            val terminal = TerminalRunRpc.run(local, argv = Optional.Value(listOf("sleep", "100")))
                            MachineAddRpc.add(
                                local,
                                name = OptionalNullable.Value("rohan"),
                                via = OptionalNullable.Value(script.toString()),
                            )
                            MachineConnectRpc.connect(local, "rohan")
                            val docInitialSeq = docs.snapshot.seq
                            val allMissed = receiveMissed(all)
                            val docMissed = assertIs<MissedNotification>(withTimeout(15_000) { docs.receive() })
                            assertTrue(docMissed.seq >= docInitialSeq)
                            assertEquals(listOf(terminal.address), allMissed.snapshot.terminals.map { it.address })
                            assertEquals(allMissed.snapshot, all.snapshot)
                            assertTrue(docMissed.snapshot.terminals.isEmpty())
                            assertEquals(docMissed.snapshot, docs.snapshot)
                            assertEquals(docMissed.seq, docMissed.snapshot.seq)
                            val onPeer = OptionalNullable.Value("rohan")
                            val before = DocGetRpc.get(local, "app.state", onPeer)
                            assertEquals(DocGetResult(JsonPrimitive("before"), 1u), before)
                            DocSetRpc.set(remote, "app.state", JsonPrimitive("after"), 1u)
                            val changed = assertIs<DocEvent>(withTimeout(15_000) { docs.receive() })
                            assertEquals("rohan", changed.machine)
                            assertEquals("app.state", changed.name)
                            assertEquals(2uL, changed.version)
                            assertTrue(changed.seq > docMissed.seq)
                            val after = DocGetRpc.get(local, "app.state", onPeer)
                            assertEquals(DocGetResult(JsonPrimitive("after"), 2u), after)
                            docs.close()
                            all.close()
                        } finally {
                            local.close()
                            remote.close()
                        }
                    }
                }
            }
        }
    }

    private suspend fun receiveMissed(subscription: EventSubscription): MissedNotification =
        withTimeout(15_000) {
            var observedSeq = subscription.snapshot.seq
            while (true) {
                val next = subscription.receive()
                if (next is MissedNotification) {
                    assertTrue(next.seq >= observedSeq)
                    return@withTimeout next
                }
                next.seq?.let { observedSeq = it }
            }
            error("unreachable")
        }

    private fun peerRoute(
        core: PinnedCoreFixture,
        peer: PinnedCoreFixture,
    ): java.nio.file.Path {
        val config = peer.transportConfig()
        val script = core.scratch.resolve("peer-route")
        val exports =
            listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
                .joinToString("\n") { "export $it='${config.environment.getValue(it)}'" }
        Files.writeString(
            script,
            """#!/bin/sh
                |$exports
                |cd '${config.environment.getValue("HOME")}'
                |exec '${config.executable}' connect
                |
            """.trimMargin(),
        )
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"))
        return script
    }
}
