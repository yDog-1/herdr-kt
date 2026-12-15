package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.InitialSize
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PinnedCoreTerminalListOutcomesTest {
    @Test
    fun listPreservesLocalLiveAndFinishedRecords() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(20_000) {
                    core.withTerminalPeerSession { session ->
                        val cwd = core.scratch.toRealPath().toString()
                        val argv = listOf("sleep", "60")
                        val size = InitialSize(cols = 93u, rows = 31u)
                        val live =
                            TerminalRunRpc
                                .run(
                                    session,
                                    argv = Optional.Value(argv),
                                    cwd = OptionalNullable.Value(cwd),
                                    name = OptionalNullable.Value("worker"),
                                    size = OptionalNullable.Value(size),
                                ).address
                        val done = session.runListChild(mapOf("job" to "résumé"), OptionalNullable.Value(live))
                        val listed = TerminalListRpc.list(session, all = Optional.Value(true)).terminals
                        assertEquals(setOf(live, done), listed.map { it.address }.toSet())

                        val worker = listed.single { it.address == live }
                        assertEquals("live", worker.state)
                        assertEquals(OptionalNullable.Value("worker"), worker.name)
                        assertEquals(argv, worker.argv)
                        assertEquals(cwd, worker.cwd)
                        assertEquals(size.cols, worker.cols)
                        assertEquals(size.rows, worker.rows)
                        assertEquals(OptionalNullable.Null, worker.parent)
                        assertEquals(OptionalNullable.Null, worker.finishedMs)
                        assertEquals(OptionalNullable.Null, worker.exitCode)
                        assertTrue(worker.createdMs > 0uL)

                        val child = listed.single { it.address == done }
                        assertEquals("finished", child.state)
                        assertEquals(OptionalNullable.Value(live), child.parent)
                        assertEquals(listOf("sh", "-c", "exit 17"), child.argv)
                        assertEquals(mapOf("job" to "résumé"), child.labels)
                        assertEquals(OptionalNullable.Value("exited"), child.reason)
                        assertEquals(OptionalNullable.Value(17), child.exitCode)
                        val finishedMs = assertIs<OptionalNullable.Value<ULong>>(child.finishedMs).value
                        assertTrue(finishedMs >= child.createdMs && child.createdMs > 0uL)
                    }
                }
            }
        }
    }

    @Test
    fun listAggregatesFilteredCountsAndQualifiesPeerRecords() =
        withTerminalPeers {
            val labels = mapOf("team" to "opérations", "address" to "literal")
            val filter = Optional.Value(labels)
            val here = local.runListChild(labels)
            val parent = TerminalRunRpc.run(remote, argv = Optional.Value(listOf("sleep", "60"))).address
            val there = remote.runListChild(labels, OptionalNullable.Value(parent))
            remote.runListChild(labels + ("team" to "different"))

            val hidden = TerminalListRpc.list(local, labels = filter)
            assertEquals(emptyList(), hidden.terminals)
            assertEquals(2uL, hidden.hiddenFinished)
            val machine = hidden.machines.single()
            assertEquals(TERMINAL_PEER, machine.name)
            assertEquals(machineId, machine.id)
            assertEquals("connected", machine.state)
            assertEquals(Optional.Value(true), machine.temporary)
            assertEquals(Optional.Value(true), machine.via)
            val peerHidden = TerminalListRpc.list(remote, labels = filter)
            assertEquals(emptyList(), peerHidden.terminals)
            assertEquals(1uL, peerHidden.hiddenFinished)

            val direct = TerminalListRpc.list(remote, all = Optional.Value(true), labels = filter)
            val directRecord = direct.terminals.single()
            assertEquals(there, directRecord.address)
            assertEquals(OptionalNullable.Value(parent), directRecord.parent)
            assertEquals(labels, directRecord.labels)
            assertTrue(direct.machines.isEmpty())

            val aggregate = TerminalListRpc.list(local, all = Optional.Value(true), labels = filter)
            assertEquals(0uL, aggregate.hiddenFinished)
            assertEquals(hidden.machines, aggregate.machines)
            val qualified = "$TERMINAL_PEER/$there"
            assertEquals(listOf(here, qualified), aggregate.terminals.map { it.address })
            val expected =
                directRecord.copy(
                    address = qualified,
                    parent = OptionalNullable.Value("$TERMINAL_PEER/$parent"),
                    labels = labels + ("address" to "$TERMINAL_PEER/literal"),
                )
            assertEquals(expected, aggregate.terminals.last())
        }
}

private suspend fun HerdrSession.runListChild(
    labels: Map<String, String>,
    parent: OptionalNullable<String> = OptionalNullable.Omitted,
): String =
    TerminalRunRpc
        .run(
            this,
            argv = Optional.Value(listOf("sh", "-c", "exit 17")),
            labels = Optional.Value(labels),
            noNotify = Optional.Value(true),
            parent = parent,
            wait = Optional.Value(true),
            timeout = OptionalNullable.Value(5.0),
        ).address
