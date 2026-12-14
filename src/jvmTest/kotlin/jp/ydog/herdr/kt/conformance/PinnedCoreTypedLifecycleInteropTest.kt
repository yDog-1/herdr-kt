package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeysRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PinnedCoreTypedLifecycleInteropTest {
    @Test
    fun terminalLifecycleBindingsDecodeAgainstThePinnedCore() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                    try {
                        val run =
                            TerminalRunRpc.run(
                                session,
                                argv =
                                    Optional.Value(
                                        listOf("/bin/sh", "-c", "read -r line; printf '<%s>' \"\$line\""),
                                    ),
                                name = OptionalNullable.Value("typed"),
                                labels = Optional.Value(mapOf("suite" to "rpc03")),
                            )
                        val address = run.address
                        assertEquals(OptionalNullable.Value("typed"), run.name)
                        assertEquals("live", TerminalGetRpc.get(session, terminal = address).state)
                        TerminalKeysRpc.keys(session, terminal = address, keys = listOf("h", "i", "enter"))
                        val waited =
                            TerminalWaitRpc.wait(
                                session,
                                terminal = OptionalNullable.Value(address),
                                output = OptionalNullable.Value("hi"),
                                timeout = OptionalNullable.Value(5.0),
                            )
                        assertTrue(waited.ended)
                        assertEquals(OptionalNullable.Value(0), waited.exitCode)
                        val read = TerminalReadRpc.read(session, terminal = address, lines = Optional.Value(2uL))
                        assertTrue(read.text.contains("<hi>"))
                        val labelled =
                            TerminalLabelRpc.label(session, terminal = address, labels = mapOf("checked" to "yes"))
                        assertEquals("yes", labelled.labels["checked"])
                        val listed =
                            TerminalListRpc.list(
                                session,
                                all = Optional.Value(true),
                                labels = Optional.Value(mapOf("checked" to "yes")),
                            )
                        assertTrue(listed.terminals.any { it.address == address })
                        assertEquals(address, TerminalRmRpc.rm(session, terminal = address).removed)
                        val failure = assertFailsWith<RpcException> { TerminalGetRpc.get(session, terminal = address) }
                        assertEquals(
                            "not_found",
                            failure.data!!
                                .jsonObject
                                .getValue("kind")
                                .jsonPrimitive.content,
                        )
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }
}
