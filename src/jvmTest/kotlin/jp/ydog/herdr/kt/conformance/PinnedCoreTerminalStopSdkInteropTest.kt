package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PinnedCoreTerminalStopSdkInteropTest {
    @Test
    fun terminalInitiatedStopAllowsFreshTypedRun() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(25_000) {
                    val transport = core.connectTransport()
                    val original = HerdrSession.connect(transport)
                    val oldPid: UInt
                    try {
                        oldPid = ServerStatusRpc.status(original).pid
                        val config = core.transportConfig()
                        TerminalRunRpc.run(
                            original,
                            argv =
                                Optional.Value(
                                    listOf(
                                        "/bin/sh",
                                        "-c",
                                        """while [ ! -f "$1" ]; do sleep 0.05; done; exec "$2" server stop""",
                                        "sh",
                                        core.scratch.resolve("stop").toString(),
                                        config.executable,
                                    ),
                                ),
                            env = Optional.Value(config.environment),
                        )
                        core.touch("stop")
                        assertEquals(0, withTimeout(10_000) { transport.awaitExit() })
                    } finally {
                        original.close()
                    }
                    val replacement = HerdrSession.connect(core.connectTransport())
                    try {
                        assertNotEquals(oldPid, ServerStatusRpc.status(replacement).pid)
                        val marker = "after-stop-${UUID.randomUUID()}"
                        val terminal =
                            TerminalRunRpc
                                .run(
                                    replacement,
                                    argv = Optional.Value(listOf("/bin/sh", "-c", "echo $1", "sh", marker)),
                                ).address
                        assertTrue(TerminalWaitRpc.wait(replacement, terminal = OptionalNullable.Value(terminal)).ended)
                        assertTrue(TerminalReadRpc.read(replacement, terminal).text.contains(marker))
                    } finally {
                        replacement.close()
                    }
                }
            }
        }
}
