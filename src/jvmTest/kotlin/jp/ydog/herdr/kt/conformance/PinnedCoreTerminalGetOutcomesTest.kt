package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.RpcException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PinnedCoreTerminalGetOutcomesTest {
    @Test
    fun getPreservesLocalAndRoutedTerminalResultsAndErrors() =
        withTerminalPeers {
            val argv = listOf("sleep", "60")
            val labels = mapOf("team" to "remote")
            val address =
                TerminalRunRpc
                    .run(
                        remote,
                        argv = Optional.Value(argv),
                        name = OptionalNullable.Value("worker"),
                        labels = Optional.Value(labels),
                    ).address
            val qualified = "$TERMINAL_PEER/$address"
            val direct = TerminalGetRpc.get(remote, address)
            val routed = TerminalGetRpc.get(local, "$machineId/worker")
            assertEquals(qualified, routed.address)
            assertEquals(direct.copy(address = qualified), routed)
            assertEquals(argv, routed.argv)
            assertEquals(labels, routed.labels)
            val self = HelloRpc.result(remote).core
            assertEquals(direct, TerminalGetRpc.get(remote, "${self.name}/$address"))
            assertError("not_found") { TerminalGetRpc.get(local, "worker") }
            assertError("not_found") { TerminalGetRpc.get(local, "$TERMINAL_PEER/missing") }
            assertError("machine_unknown") { TerminalGetRpc.get(local, "missing-machine/$address") }
            assertError("invalid_params", -32602) { TerminalGetRpc.get(local, "$TERMINAL_PEER/") }

            val mode = peer.scratch.resolve("route-mode")
            publishTerminalPeerMode(mode, "offline")
            peer.stopServer()
            awaitTerminalPeerState(local, "unreachable")
            assertError("unavailable") { TerminalGetRpc.get(local, qualified) }
            publishTerminalPeerMode(mode, "generation")
            awaitTerminalPeerState(local, "needs_update")
            assertError("needs_update") { TerminalGetRpc.get(local, qualified) }
        }

    @Test
    fun getPreservesFinishedExit() =
        withTerminalPeers {
            val address = TerminalRunRpc.run(local, argv = Optional.Value(listOf("sh", "-c", "exit 17"))).address
            val finished =
                withTimeout(10_000) {
                    while (true) {
                        val value = TerminalGetRpc.get(local, address)
                        if (value.state == "finished") return@withTimeout value
                        delay(20)
                    }
                    error("unreachable")
                }
            assertEquals(OptionalNullable.Value("exited"), finished.reason)
            assertEquals(OptionalNullable.Value(17), finished.exitCode)
        }

    private suspend fun assertError(
        kind: String,
        code: Int = -32000,
        block: suspend () -> Unit,
    ) {
        val error = assertFailsWith<RpcException> { block() }
        assertEquals(code, error.code)
        assertEquals(
            kind,
            error.data
                ?.jsonObject
                ?.get("kind")
                ?.jsonPrimitive
                ?.content,
        )
    }
}
