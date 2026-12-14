package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.DocEvent
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.LabelsEvent
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class PinnedCoreTypedEventReleaseTest {
    @Test
    fun filtersPickTerminalsByAddressOrLabel(): Unit =
        runBlocking {
            PinnedCoreFixture.start(mapOf("HC_FOREGROUND_MS" to "60000")).use { core ->
                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                try {
                    val a = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "100"))).address
                    val b = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "100"))).address
                    TerminalLabelRpc.label(session, terminal = a, labels = mapOf("team" to "red"))
                    val byAddress = Events.subscribe(session, terminal = b)
                    val byLabel = Events.subscribe(session, labels = mapOf("team" to "red"))
                    assertEquals(listOf(b), byAddress.snapshot.terminals.map { it.address })
                    assertEquals(listOf(a), byLabel.snapshot.terminals.map { it.address })
                    TerminalLabelRpc.label(session, terminal = a, labels = mapOf("marker" to "first"))
                    TerminalLabelRpc.label(session, terminal = b, labels = mapOf("marker" to "second"))
                    TerminalLabelRpc.label(session, terminal = a, labels = mapOf("marker" to "third"))
                    withTimeout(10_000) {
                        val first = assertIs<LabelsEvent>(byLabel.receive())
                        val second = assertIs<LabelsEvent>(byAddress.receive())
                        val third = assertIs<LabelsEvent>(byLabel.receive())
                        assertEquals(a, first.terminal)
                        assertEquals("first", first.labels["marker"])
                        assertEquals(b, second.terminal)
                        assertEquals("second", second.labels["marker"])
                        assertEquals(a, third.terminal)
                        assertEquals("third", third.labels["marker"])
                        assertEquals(first.seq + 1uL, second.seq)
                        assertEquals(second.seq + 1uL, third.seq)
                    }
                    val failure =
                        assertFailsWith<RpcException> { Events.subscribe(session, terminal = "t99") }
                    val kind =
                        failure.data!!
                            .jsonObject
                            .getValue("kind")
                            .jsonPrimitive.content
                    assertEquals("not_found", kind)
                } finally {
                    session.close()
                }
            }
        }

    @Test
    fun documentSubscriberHearsTheNamesItNamed(): Unit =
        runBlocking {
            PinnedCoreFixture.start(mapOf("HC_FOREGROUND_MS" to "60000")).use { core ->
                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                try {
                    val selected = Events.subscribe(session, docs = listOf("app", "job.*"))
                    val all = Events.subscribe(session)
                    for (name in listOf("app2", "app", "jobs", "job.7", "job.")) {
                        DocSetRpc.set(session, name = name, value = JsonPrimitive(name), version = 0uL)
                    }
                    withTimeout(10_000) {
                        val observed = (1..5).map { assertIs<DocEvent>(all.receive()) }
                        assertEquals(listOf("app2", "app", "jobs", "job.7", "job."), observed.map { it.name })
                        val filtered = (1..3).map { assertIs<DocEvent>(selected.receive()) }
                        assertEquals(listOf("app", "job.7", "job."), filtered.map { it.name })
                        assertEquals(listOf(observed[1].seq, observed[3].seq, observed[4].seq), filtered.map { it.seq })
                        assertEquals(listOf(1uL, 1uL, 1uL), filtered.map { it.version })
                    }
                } finally {
                    session.close()
                }
            }
        }
}
