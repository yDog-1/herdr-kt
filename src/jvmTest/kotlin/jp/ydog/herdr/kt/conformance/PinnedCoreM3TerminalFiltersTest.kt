package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.StatusEvent
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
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
import kotlin.test.assertIs

class PinnedCoreM3TerminalFiltersTest {
    @Test
    fun typedFiltersSelectTerminalByAddressOrLabel(): Unit =
        runBlocking {
            PinnedCoreFixture.start(mapOf("HC_FOREGROUND_MS" to "60000")).use { core ->
                withTimeout(30_000) {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val session = HerdrSession.connect(transport, framed = true)
                    try {
                        suspend fun run(
                            gate: String,
                            labels: Map<String, String>,
                            after: String = "",
                        ): String =
                            TerminalRunRpc
                                .run(
                                    session,
                                    argv =
                                        Optional.Value(
                                            listOf(
                                                "sh",
                                                "-c",
                                                """while [ ! -e $gate ]; do sleep 0.02; done; """ +
                                                    """printf '\033]7501;state=working\033\\'; $after sleep 100""",
                                            ),
                                        ),
                                    cwd = OptionalNullable.Value(core.scratch.toString()),
                                    labels = Optional.Value(labels),
                                ).address
                        val a =
                            run(
                                "a",
                                mapOf("team" to "red"),
                                """while [ ! -e a2 ]; do sleep 0.02; done; """ +
                                    """printf '\033]7501;state=working:progress=1\033\\';""",
                            )
                        val b = run("b", emptyMap())
                        val byAddress = Events.subscribe(session, terminal = b)
                        val byLabel = Events.subscribe(session, labels = mapOf("team" to "red"))
                        assertEquals(listOf(b), byAddress.snapshot.terminals.map { it.address })
                        assertEquals(listOf(a), byLabel.snapshot.terminals.map { it.address })
                        core.touch("a")
                        val aEvent = assertIs<StatusEvent>(byLabel.receive())
                        assertEquals(a, aEvent.terminal)
                        assertEquals("working", aEvent.status?.state)
                        core.touch("b")
                        val bEvent = assertIs<StatusEvent>(byAddress.receive())
                        assertEquals(b, bEvent.terminal)
                        assertEquals("working", bEvent.status?.state)
                        core.touch("a2")
                        val later = assertIs<StatusEvent>(byLabel.receive())
                        assertEquals(a, later.terminal)
                        assertEquals("working", later.status?.state)
                        val error = assertFailsWith<RpcException> { Events.subscribe(session, terminal = "t99") }
                        assertEquals(
                            "not_found",
                            error.data
                                ?.jsonObject
                                ?.getValue("kind")
                                ?.jsonPrimitive
                                ?.content,
                        )
                    } finally {
                        session.close()
                        transport.close()
                    }
                }
            }
        }
}
