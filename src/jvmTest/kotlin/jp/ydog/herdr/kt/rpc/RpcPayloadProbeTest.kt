package jp.ydog.herdr.kt.rpc

import jp.ydog.herdr.kt.rpc.generated.MachineRmRpc
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerRestartRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutChunkRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.ScriptedTransport
import jp.ydog.herdr.kt.session.methodName
import jp.ydog.herdr.kt.session.plainResult
import jp.ydog.herdr.kt.session.requestId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// Fixtures are fitted to schema/hc.openrpc.json at Core d21484342a1431b018f41e753b328ad049983649.
class RpcPayloadProbeTest {
    @Test
    fun fittedFixturesStillMatchThePinnedSchema() {
        val schema = Json.parseToJsonElement(Files.readString(Path.of("schema/hc.openrpc.json"))).jsonObject
        val methods =
            schema.getValue("methods").jsonArray.associate {
                it.jsonObject
                    .getValue("name")
                    .jsonPrimitive.content to it.jsonObject
            }
        val schemas =
            schema
                .getValue("components")
                .jsonObject
                .getValue("schemas")
                .jsonObject

        fun method(
            name: String,
            params: List<Triple<String, Boolean, String>>,
            result: String,
        ) {
            val entry = methods.getValue(name)
            assertEquals("by-name", entry.getValue("paramStructure").jsonPrimitive.content)
            val actual =
                entry.getValue("params").jsonArray.map {
                    val p = it.jsonObject
                    Triple(
                        p.getValue("name").jsonPrimitive.content,
                        p.getValue("required").jsonPrimitive.content == "true",
                        p
                            .getValue("schema")
                            .jsonObject
                            .getValue("type")
                            .toString(),
                    )
                }
            assertEquals(params, actual)
            val resultSchema =
                entry
                    .getValue("result")
                    .jsonObject
                    .getValue("schema")
                    .jsonObject
            assertEquals("#/components/schemas/$result", resultSchema.getValue("\$ref").jsonPrimitive.content)
        }
        method("server.restart", listOf(Triple("environment", false, """["object","null"]""")), "StopResult")
        method("machine.rm", listOf(Triple("machine", true, """"string"""")), "RemoveResult")
        method(
            "terminal.put_chunk",
            listOf(
                Triple("data", true, """"string""""),
                Triple("offset", true, """"integer""""),
                Triple("transfer", true, """"string""""),
            ),
            "PutPieceResult",
        )
        val results =
            listOf(
                Triple("StopResult", "stopped", "boolean"),
                Triple("RemoveResult", "removed", "string"),
                Triple("PutPieceResult", "bytes", "integer"),
            )
        for ((name, field, type) in results) {
            val model = schemas.getValue(name).jsonObject
            assertEquals(listOf(field), model.getValue("required").jsonArray.map { it.jsonPrimitive.content })
            val property =
                model
                    .getValue("properties")
                    .jsonObject
                    .getValue(field)
                    .jsonObject
            assertEquals(type, property.getValue("type").jsonPrimitive.content)
        }
        val restart = methods.getValue("server.restart")
        val env =
            restart
                .getValue("params")
                .jsonArray
                .single()
                .jsonObject
                .getValue("schema")
                .jsonObject
        assertEquals(
            "string",
            env
                .getValue("additionalProperties")
                .jsonObject
                .getValue("type")
                .jsonPrimitive.content,
        )
    }

    @Test
    fun routesAndPayloadsForThreeFittedBindings() =
        runBlocking {
            val probe =
                PayloadProbe(
                    listOf(
                        Exchange("server.restart", "{}", """{"stopped":true}"""),
                        Exchange("server.restart", """{"environment":null}""", """{"stopped":false}"""),
                        Exchange("server.restart", """{"environment":{"PATH":"/bin"}}""", """{"stopped":true}"""),
                        Exchange("machine.rm", """{"machine":"node-a"}""", """{"removed":"node-a"}"""),
                        Exchange(
                            "terminal.put_chunk",
                            """{"data":"YWJj","offset":42,"transfer":"t1"}""",
                            """{"bytes":45}""",
                        ),
                    ),
                )
            probe.run { session ->
                assertEquals(true, ServerRestartRpc.restart(session).stopped)
                assertEquals(false, ServerRestartRpc.restart(session, OptionalNullable.Null).stopped)
                val environment = OptionalNullable.Value(mapOf("PATH" to "/bin"))
                assertEquals(true, ServerRestartRpc.restart(session, environment).stopped)
                assertEquals("node-a", MachineRmRpc.rm(session, "node-a").removed)
                assertEquals(45uL, TerminalPutChunkRpc.putChunk(session, "YWJj", 42uL, "t1").bytes)
            }
        }

    @Test
    fun missingOrWrongRequiredResultIsRejected() =
        runBlocking {
            for (bad in listOf("{}", """{"removed":12}""")) {
                val probe = PayloadProbe(listOf(Exchange("machine.rm", """{"machine":"node-a"}""", bad)))
                probe.run { session ->
                    assertFailsWith<IllegalArgumentException> { MachineRmRpc.rm(session, "node-a") }
                }
            }
        }

    @Test
    fun probeRejectsWrongRouteAndPayload() {
        val expected = Exchange("machine.rm", """{"machine":"node-a"}""", "{}")
        assertFailsWith<AssertionError> { expected.check("machine.rename", jsonObject("""{"machine":"node-a"}""")) }
        assertFailsWith<AssertionError> { expected.check("machine.rm", jsonObject("""{"machine":"wrong"}""")) }
        assertFailsWith<AssertionError> { expected.check("machine.rm", jsonObject("{}")) }
    }
}

private fun jsonObject(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

private data class Exchange(
    val method: String,
    val params: String,
    val result: String,
) {
    fun check(
        actualMethod: String,
        actualParams: JsonObject,
    ) {
        assertEquals(method, actualMethod, "wire method")
        assertEquals(jsonObject(params), actualParams, "wire parameters for $method")
    }
}

private class PayloadProbe(
    private val exchanges: List<Exchange>,
) {
    suspend fun run(block: suspend (HerdrSession) -> Unit) {
        var index = 0
        val session =
            HerdrSession.connect(
                ScriptedTransport { request, _ ->
                    if (request.methodName() == "hello") {
                        val hello =
                            """{"generation":1,"framed":false,"version":"0.1.23",""" +
                                """"core":{"id":"id","name":"name"},"methods":[],"features":[]}"""
                        plainResult(request.requestId(), hello)
                    } else {
                        val exchange = exchanges[index++]
                        exchange.check(request.methodName(), request.getValue("params").jsonObject)
                        plainResult(request.requestId(), exchange.result)
                    }
                },
            )
        try {
            block(session)
            assertEquals(exchanges.size, index, "unconsumed exchanges")
        } finally {
            session.close()
        }
    }
}
