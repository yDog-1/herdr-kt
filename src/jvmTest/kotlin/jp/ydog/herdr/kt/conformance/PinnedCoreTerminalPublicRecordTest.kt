package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PinnedCoreTerminalPublicRecordTest {
    @Test
    fun getAndLabelReturnPublicTerminalRecords() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(20_000) {
                    val session = HerdrSession.connect(core.connectTransport(), framed = false)
                    try {
                        val argv = listOf("sh", "-c", "echo hi; exec sleep 100")
                        val address =
                            TerminalRunRpc
                                .run(session, argv = Optional.Value(argv), wait = Optional.Value(false))
                                .address
                        while (!TerminalReadRpc.read(session, address).text.contains("hi")) {
                            delay(25)
                        }

                        val labeled = TerminalLabelRpc.label(session, mapOf("k" to "v"), address)
                        assertEquals(address, labeled.address)
                        assertEquals(mapOf("k" to "v"), labeled.labels)

                        val target = buildJsonObject { put("terminal", address) }
                        val get = assertIs<JsonObject>(session.call("terminal.get", target))
                        val updatedLabels = buildJsonObject { put("k", "updated") }
                        val changes =
                            buildJsonObject {
                                put("terminal", address)
                                put("labels", updatedLabels)
                            }
                        val label = assertIs<JsonObject>(session.call("terminal.label", changes))
                        assertEquals(buildJsonObject { put("k", "v") }, get["labels"], "terminal.get labels")
                        assertEquals(updatedLabels, label["labels"], "terminal.label labels")
                        assertEquals(address, TerminalGetRpc.get(session, address).address)

                        val privateFields = setOf("news", "seen", "scope", "holder", "printed")
                        for ((method, record) in mapOf("terminal.get" to get, "terminal.label" to label)) {
                            assertEquals(JsonPrimitive(address), record["address"], "$method address")
                            assertEquals(JsonPrimitive("live"), record["state"], "$method state")
                            assertEquals(JsonArray(argv.map(::JsonPrimitive)), record["argv"], "$method argv")
                            assertEquals(emptySet(), record.keys intersect privateFields, "$method bookkeeping fields")
                        }
                    } finally {
                        session.close()
                    }
                }
            }
        }
}
