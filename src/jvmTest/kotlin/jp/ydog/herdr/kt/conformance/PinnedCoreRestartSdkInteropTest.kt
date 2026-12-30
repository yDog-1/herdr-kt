package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.MachineExecRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerRestartRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PinnedCoreRestartSdkInteropTest {
    @Test
    fun restartReplacesEnvironmentForNewChild() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val fixtureConfig = core.transportConfig()
                val environment =
                    fixtureConfig.environment.filterKeys {
                        it in setOf("HOME", "HC_SESSION", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME")
                    } + mapOf("PATH" to "/usr/bin:/bin", "HERDR_RPC03_VALUE" to "original")
                val config = LocalProcessConfig(fixtureConfig.executable, fixtureConfig.arguments, environment)
                val originalTransport = LocalProcessTransport.start(config)
                val original = HerdrSession.connect(originalTransport)
                val originalPid: UInt
                try {
                    originalPid = ServerStatusRpc.status(original).pid
                    assertEquals("", childValue(original))
                    val replacementEnvironment = environment + ("HERDR_RPC03_VALUE" to "replacement")
                    assertTrue(
                        ServerRestartRpc
                            .restart(original, environment = OptionalNullable.Value(replacementEnvironment))
                            .stopped,
                    )
                    // Core removes its listening endpoint before closing this connection.
                    withTimeout(10_000) { originalTransport.awaitExit() }
                } finally {
                    original.close()
                }
                val replacement = HerdrSession.connect(LocalProcessTransport.start(config))
                try {
                    assertNotEquals(originalPid, ServerStatusRpc.status(replacement).pid)
                    assertEquals("replacement", childValue(replacement))
                } finally {
                    replacement.close()
                }
            }
        }

    @Test
    fun restartRejectsReplacementEnvironmentWithoutPath() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(10_000) {
                    val session = HerdrSession.connect(core.connectTransport())
                    try {
                        val originalPid = ServerStatusRpc.status(session).pid
                        assertTrue(originalPid > 0u)

                        val error =
                            assertFailsWith<RpcException> {
                                ServerRestartRpc.restart(
                                    session,
                                    environment = OptionalNullable.Value(mapOf("HERDR_RPC03_VALUE" to "replacement")),
                                )
                            }
                        assertEquals(-32602, error.code)
                        assertEquals("replacement environment must include PATH", error.message)
                        val data = error.data?.jsonObject
                        assertEquals("invalid_params", data?.get("kind")?.jsonPrimitive?.content)
                        assertEquals("see `hc schema`", data?.get("hint")?.jsonPrimitive?.content)

                        // No reconnect: the same SDK session must still reach the original Core.
                        assertEquals(originalPid, ServerStatusRpc.status(session).pid)
                    } finally {
                        session.close()
                    }
                }
            }
        }

    private suspend fun childValue(session: HerdrSession): String {
        val result =
            MachineExecRpc.exec(
                session,
                argv = Optional.Value(listOf("/bin/sh", "-c", "printf '%s' \"\$HERDR_RPC03_VALUE\"")),
                timeout = OptionalNullable.Value(5.0),
            )
        assertEquals(OptionalNullable.Value(0), result.code)
        assertFalse(result.timedOut)
        assertFalse(result.truncated)
        return Base64.getDecoder().decode(result.stdout).decodeToString()
    }
}
