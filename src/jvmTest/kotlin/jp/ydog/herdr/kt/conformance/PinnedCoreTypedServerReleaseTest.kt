package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerRestartRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStopRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PinnedCoreTypedServerReleaseTest {
    @Test
    fun stopReturnsResponseAndStopsOnlyItsOwnSession() =
        PinnedCoreFixture.start().use { core ->
            PinnedCoreFixture.start().use { otherCore ->
                runBlocking {
                    withTimeout(30_000) {
                        val transport = LocalProcessTransport.start(core.transportConfig())
                        val session = HerdrSession.connect(transport)
                        val other = HerdrSession.connect(LocalProcessTransport.start(otherCore.transportConfig()))
                        try {
                            val otherPid = ServerStatusRpc.status(other).pid
                            val oldPid = ServerStatusRpc.status(session).pid
                            val terminal =
                                TerminalRunRpc
                                    .run(session, argv = Optional.Value(listOf("/bin/sh", "-c", "exec sleep 100")))
                                    .address
                            assertEquals("live", TerminalGetRpc.get(session, terminal).state)
                            val kept =
                                TerminalRunRpc
                                    .run(
                                        session,
                                        argv = Optional.Value(listOf("/bin/sh", "-c", "exec sleep 100")),
                                        keep = Optional.Value(true),
                                    ).address
                            val originalKeptPid = TerminalGetRpc.get(session, kept).pid
                            assertTrue(originalKeptPid is OptionalNullable.Value)
                            assertTrue(ServerStopRpc.stop(session).stopped)
                            transport.awaitExit()
                            assertEquals(otherPid, ServerStatusRpc.status(other).pid)
                            val fresh = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                            try {
                                assertNotEquals(oldPid, ServerStatusRpc.status(fresh).pid)
                                val stopped = TerminalGetRpc.get(fresh, terminal)
                                assertEquals("finished", stopped.state)
                                assertEquals(OptionalNullable.Value("server_stop"), stopped.reason)
                                withTimeout(10_000) {
                                    while (true) {
                                        val recovered = TerminalGetRpc.get(fresh, kept)
                                        if (recovered.state == "live" &&
                                            recovered.pid is OptionalNullable.Value && recovered.pid != originalKeptPid
                                        ) {
                                            break
                                        }
                                        delay(50)
                                    }
                                }
                            } finally {
                                fresh.close()
                            }
                        } finally {
                            session.close()
                            other.close()
                        }
                    }
                }
            }
        }

    @Test
    fun restartReturnsResponseAndRetainsRunningTerminal() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val session = HerdrSession.connect(transport)
                    try {
                        val oldPid = ServerStatusRpc.status(session).pid
                        val terminal =
                            TerminalRunRpc
                                .run(
                                    session,
                                    argv = Optional.Value(listOf("/bin/sh", "-c", "echo ready; sleep 100")),
                                ).address
                        assertEquals("live", TerminalGetRpc.get(session, terminal).state)
                        assertTrue(ServerRestartRpc.restart(session).stopped)
                        transport.awaitExit()
                        val fresh = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                        try {
                            assertNotEquals(oldPid, ServerStatusRpc.status(fresh).pid)
                            assertEquals("live", TerminalGetRpc.get(fresh, terminal).state)
                        } finally {
                            fresh.close()
                        }
                    } finally {
                        session.close()
                    }
                }
            }
        }
}
