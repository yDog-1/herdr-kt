package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PinnedCoreTerminalRmRoutingTest {
    @Test
    fun rmUsesBareLocalAndQualifiedPeerAddresses() =
        withTerminalPeers {
            val there = startWorker(remote)
            val name = "worker"
            val qualified = "$TERMINAL_PEER/$there"
            rmError("not_found") { TerminalRmRpc.rm(local, name) }
            rmError("live") { TerminalRmRpc.rm(local, "$machineId/$name") }
            rmError("invalid_params", -32602) { TerminalRmRpc.rm(local, "$TERMINAL_PEER/") }
            assertEquals("live", TerminalGetRpc.get(remote, there).state)

            val here = startWorker(local)
            assertEquals(there, here)
            assertEquals("finished", TerminalKillRpc.kill(local, here).state)
            assertEquals(here, TerminalRmRpc.rm(local, name).removed)
            assertEquals("live", TerminalGetRpc.get(remote, there).state)
            assertEquals("finished", TerminalKillRpc.kill(remote, there).state)
            assertEquals(qualified, TerminalRmRpc.rm(local, "$machineId/$name").removed)
            rmError("not_found") { TerminalRmRpc.rm(local, qualified) }
            rmError("not_found") { TerminalGetRpc.get(remote, there) }
        }

    @Test
    fun rmPreservesPeerPersistenceErrorAfterRemovingRecord() =
        withTerminalPeers {
            val address = startWorker(remote)
            assertEquals("finished", TerminalKillRpc.kill(remote, address).state)
            val qualified = "$TERMINAL_PEER/$address"
            peer.withBlockedTerminalSave {
                val failure = rmError("unavailable") { TerminalRmRpc.rm(local, qualified) }
                assertTrue(failure.message.startsWith("cannot save terminals:"), failure.message)
                rmError("not_found") { TerminalGetRpc.get(local, qualified) }
            }
        }

    @Test
    fun rmDeniesReverseOnlyPeerEvenAfterDisconnect() =
        withTerminalPeers {
            val target = startWorker(local)
            assertEquals("finished", TerminalKillRpc.kill(local, target).state)
            val reverse = "${HelloRpc.result(local).core.id}/$target"

            rmError("denied") { TerminalRmRpc.rm(remote, reverse) }
            assertEquals("finished", TerminalGetRpc.get(local, target).state)
            core.stopServer()
            withTimeout(10_000) {
                while (true) {
                    val failure = assertFailsWith<RpcException> { TerminalGetRpc.get(remote, reverse) }
                    if (failure.message.endsWith(" is not connected")) break
                    delay(25)
                }
            }
            rmError("denied") { TerminalRmRpc.rm(remote, reverse) }
        }

    @Test
    fun rmReportsUnavailableAndIncompatibleAddedMachine() =
        withTerminalPeers {
            val address = startWorker(remote)
            assertEquals("finished", TerminalKillRpc.kill(remote, address).state)
            val qualified = "$TERMINAL_PEER/$address"
            val mode = peer.scratch.resolve("route-mode")
            publishTerminalPeerMode(mode, "offline")
            peer.stopServer()
            awaitTerminalPeerState(local, "unreachable")
            rmError("unavailable") { TerminalRmRpc.rm(local, qualified) }

            peer.connect().use { assertTrue(it.callJson(1, "hello", """{"generation":1}""").containsKey("result")) }
            publishTerminalPeerMode(mode, "generation")
            awaitTerminalPeerState(local, "needs_update")
            rmError("needs_update") { TerminalRmRpc.rm(local, qualified) }

            publishTerminalPeerMode(mode, "normal")
            awaitTerminalPeerState(local, "connected")
            assertEquals("finished", TerminalGetRpc.get(local, qualified).state)
            assertEquals(qualified, TerminalRmRpc.rm(local, qualified).removed)
        }

    @Test
    fun rmReportsNeedsUpdateWhenConnectedMachineLacksMethod() =
        PinnedCoreFixture.start().use { core ->
            val script = core.scratch.resolve("missing-method.py")
            checkNotNull(javaClass.getResourceAsStream("/doc-missing-peer.py")).use { Files.copy(it, script) }
            runBlocking {
                withTimeout(20_000) {
                    core.withTerminalPeerSession { local ->
                        connectTerminalPeer(local, "python3 -I ${quotePeerCommand(script.toString())}")
                        val failure = rmError("needs_update") { TerminalRmRpc.rm(local, "$TERMINAL_PEER/t1") }
                        assertEquals("$TERMINAL_PEER's hc is older and has no terminal.rm", failure.message)
                        assertEquals(
                            JsonPrimitive("hc machine update $TERMINAL_PEER"),
                            failure.data?.jsonObject?.get("hint"),
                        )
                    }
                }
            }
        }
}

private suspend fun startWorker(session: HerdrSession): String =
    TerminalRunRpc
        .run(session, argv = Optional.Value(listOf("sleep", "60")), name = OptionalNullable.Value("worker"))
        .address

private suspend fun rmError(
    kind: String,
    code: Int = -32000,
    test: suspend () -> Unit,
): RpcException {
    val failure = assertFailsWith<RpcException> { test() }
    assertEquals(code, failure.code, failure.message)
    assertEquals(JsonPrimitive(kind), failure.data?.jsonObject?.get("kind"), failure.message)
    return failure
}
