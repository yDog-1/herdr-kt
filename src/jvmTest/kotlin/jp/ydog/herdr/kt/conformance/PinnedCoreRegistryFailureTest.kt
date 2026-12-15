package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerStopRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalInterruptRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeysRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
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

class PinnedCoreRegistryFailureTest {
    @Test
    fun typedCommandsContinueAcrossRegistryRenameFailures() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(30_000) {
                    core.withTerminalPeerSession { session ->
                        val terminal =
                            TerminalRunRpc
                                .run(
                                    session,
                                    argv = Optional.Value(listOf("sh", "-c", "trap '' INT; echo ready; exec cat")),
                                ).address
                        while (!TerminalReadRpc.read(session, terminal).text.contains("ready")) delay(20)
                        val snapshot = core.documentStore.resolveSibling("terminals.json")

                        fun blockSave() {
                            Files.delete(snapshot)
                            Files.createDirectory(snapshot)
                        }
                        blockSave()
                        try {
                            val error =
                                assertFailsWith<RpcException> {
                                    TerminalLabelRpc.label(session, mapOf("disk" to "failed"), terminal)
                                }
                            assertEquals(-32000, error.code)
                            assertEquals(JsonPrimitive("unavailable"), error.data?.jsonObject?.get("kind"))
                            assertEquals("failed", TerminalGetRpc.get(session, terminal).labels["disk"])
                            TerminalSendRpc.send(session, terminal, "written while saves fail")
                            TerminalKeysRpc.keys(session, listOf("enter"), terminal)
                            val wait =
                                TerminalWaitRpc
                                    .wait(
                                        session,
                                        terminal = OptionalNullable.Value(terminal),
                                        timeout = OptionalNullable.Value(0.1),
                                    )
                            assertEquals("timeout", wait.reason)
                            val interrupt =
                                TerminalInterruptRpc.interrupt(session, terminal, OptionalNullable.Value(0.1))
                            assertEquals("unknown", interrupt.outcome)
                            while (!TerminalReadRpc.read(session, terminal).text.contains("written while saves fail")) {
                                delay(20)
                            }
                        } finally {
                            Files.delete(snapshot)
                        }
                        val restored = TerminalLabelRpc.label(session, mapOf("disk" to "restored"), terminal)
                        assertEquals("restored", restored.labels["disk"])
                        assertEquals("restored", TerminalGetRpc.get(session, terminal).labels["disk"])
                        blockSave()
                        try {
                            assertTrue(ServerStopRpc.stop(session).stopped)
                        } finally {
                            Files.delete(snapshot)
                        }
                    }
                    core.connect().use { it.callJson(1, "hello", """{"generation":1}""") }
                    Unit
                }
            }
        }
}
