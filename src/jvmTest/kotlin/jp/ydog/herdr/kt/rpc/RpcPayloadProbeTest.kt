package jp.ydog.herdr.kt.rpc

import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.FileReadRpc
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
import kotlinx.serialization.json.JsonNull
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

    private val fixtures =
        Json
            .parseToJsonElement(requireNotNull(javaClass.getResource("/contracts/rpc-payloads.json")).readText())
            .jsonObject

    private fun cases(method: String): Map<String, JsonObject> {
        val valid =
            fixtures
                .getValue(method)
                .jsonObject
                .getValue("valid")
                .jsonArray
        val cases =
            valid.associate {
                it.jsonObject
                    .getValue("id")
                    .jsonPrimitive.content to it.jsonObject
            }
        assertEquals(valid.size, cases.size, "duplicate fixture IDs for $method")
        return cases
    }

    @Test
    fun routesAndPayloadsForThreeFittedBindings() =
        runBlocking {
            val restart = cases("server.restart")
            val machine = cases("machine.rm")
            val terminal = cases("terminal.put_chunk")
            assertEquals(setOf("omitted", "null", "value"), restart.keys)
            assertEquals(setOf("machine"), machine.keys)
            assertEquals(setOf("ordinary", "zero", "max"), terminal.keys)

            fun exchange(
                method: String,
                case: JsonObject,
            ) = Exchange(method, case.getValue("params").toString(), case.getValue("result").toString())
            val probe =
                PayloadProbe(
                    listOf(
                        exchange("server.restart", restart.getValue("omitted")),
                        exchange("server.restart", restart.getValue("null")),
                        exchange("server.restart", restart.getValue("value")),
                        exchange("machine.rm", machine.getValue("machine")),
                        exchange("terminal.put_chunk", terminal.getValue("ordinary")),
                        exchange("terminal.put_chunk", terminal.getValue("zero")),
                        exchange("terminal.put_chunk", terminal.getValue("max")),
                    ),
                )
            probe.run { session ->
                assertEquals(true, ServerRestartRpc.restart(session).stopped)
                assertEquals(false, ServerRestartRpc.restart(session, OptionalNullable.Null).stopped)
                val environment = OptionalNullable.Value(mapOf("PATH" to "/bin"))
                assertEquals(true, ServerRestartRpc.restart(session, environment).stopped)
                assertEquals("node-a", MachineRmRpc.rm(session, "node-a").removed)
                assertEquals(45uL, TerminalPutChunkRpc.putChunk(session, "YWJj", 42uL, "t1").bytes)
                assertEquals(0uL, TerminalPutChunkRpc.putChunk(session, "", 0uL, "t1").bytes)
                assertEquals(ULong.MAX_VALUE, TerminalPutChunkRpc.putChunk(session, "", ULong.MAX_VALUE, "t1").bytes)
            }
        }

    @Test
    fun storageBindingsSendFittedParametersAndDecodeResults() =
        runBlocking {
            val names = listOf("doc.get", "doc.set", "file.read")
            val ids = listOf("omitted", "null", "value")
            val exchanges =
                names.flatMap { name ->
                    val fixtures = cases(name)
                    assertEquals(ids.toSet(), fixtures.keys)
                    ids.map { id ->
                        val case = fixtures.getValue(id)
                        Exchange(name, case.getValue("params").toString(), case.getValue("result").toString())
                    }
                }
            PayloadProbe(exchanges).run { session ->
                val get = DocGetRpc.get(session, "notes")
                assertEquals(Json.parseToJsonElement("""{"items":[1,true,null]}"""), get.value)
                assertEquals(7uL, get.version)
                val getNull = DocGetRpc.get(session, "notes", OptionalNullable.Null)
                assertEquals(Json.parseToJsonElement("null"), getNull.value)
                assertEquals(0uL, getNull.version)
                val getRemote = DocGetRpc.get(session, "notes", OptionalNullable.Value("laptop"))
                assertEquals(Json.parseToJsonElement("""["x",{"active":false}]"""), getRemote.value)
                assertEquals(8uL, getRemote.version)
                val nested = Json.parseToJsonElement("""{"items":[1,true,null]}""")
                val array = Json.parseToJsonElement("""["x",{"active":false}]""")
                assertEquals(1uL, DocSetRpc.set(session, "notes", nested, 0uL).version)
                val deleted = DocSetRpc.set(session, "notes", JsonNull, 1uL, OptionalNullable.Null)
                assertEquals(2uL, deleted.version)
                assertEquals(3uL, DocSetRpc.set(session, "notes", array, 2uL, OptionalNullable.Value("laptop")).version)
                val read = FileReadRpc.read(session, "notes.txt")
                assertEquals(listOf("a\n", 1uL, 1uL, 1uL), listOf(read.text, read.first, read.last, read.lines))
                val readNull =
                    FileReadRpc
                        .read(
                            session,
                            "notes.txt",
                            OptionalNullable.Null,
                            OptionalNullable.Null,
                            OptionalNullable.Null,
                            OptionalNullable.Null,
                        )
                assertEquals(
                    listOf("", 1uL, 0uL, 0uL),
                    listOf(readNull.text, readNull.first, readNull.last, readNull.lines),
                )
                val readRemote =
                    FileReadRpc
                        .read(
                            session,
                            "notes.txt",
                            OptionalNullable.Value("/tmp"),
                            OptionalNullable.Value(2uL),
                            OptionalNullable.Value(3uL),
                            OptionalNullable.Value("laptop"),
                        )
                assertEquals(
                    listOf("c\nd\n", 3uL, 4uL, 5uL),
                    listOf(readRemote.text, readRemote.first, readRemote.last, readRemote.lines),
                )
            }
        }

    @Test
    fun storageBindingsRejectMalformedResults() =
        runBlocking {
            for (name in listOf("doc.get", "doc.set", "file.read")) {
                val fixture = fixtures.getValue(name).jsonObject
                val params = cases(name).getValue("omitted").getValue("params").toString()
                val invalid = fixture.getValue("invalidResults").jsonArray
                assertEquals(3, invalid.size)
                for (result in invalid) {
                    PayloadProbe(listOf(Exchange(name, params, result.toString()))).run { session ->
                        assertFailsWith<IllegalArgumentException> {
                            when (name) {
                                "doc.get" -> {
                                    DocGetRpc.get(session, "notes")
                                }

                                "doc.set" -> {
                                    DocSetRpc.set(
                                        session,
                                        "notes",
                                        Json.parseToJsonElement("""{"items":[1,true,null]}"""),
                                        0uL,
                                    )
                                }

                                "file.read" -> {
                                    FileReadRpc.read(session, "notes.txt")
                                }

                                else -> {
                                    error("unexpected method")
                                }
                            }
                        }
                    }
                }
            }
        }

    @Test
    fun missingOrWrongRequiredResultIsRejected() =
        runBlocking {
            val invalid =
                fixtures
                    .getValue("machine.rm")
                    .jsonObject
                    .getValue("invalidResults")
                    .jsonArray
            assertEquals(3, invalid.size)
            for (result in invalid) {
                val bad = result.toString()
                val probe = PayloadProbe(listOf(Exchange("machine.rm", """{"machine":"node-a"}""", bad)))
                probe.run { session ->
                    assertFailsWith<IllegalArgumentException> { MachineRmRpc.rm(session, "node-a") }
                }
            }
        }

    @Test
    fun unsignedResultAboveRuntimeMaximumIsRejected() =
        runBlocking {
            val probe =
                PayloadProbe(
                    listOf(
                        Exchange(
                            "terminal.put_chunk",
                            """{"data":"","offset":0,"transfer":"t1"}""",
                            """{"bytes":18446744073709551616}""",
                        ),
                    ),
                )
            probe.run { session ->
                assertFailsWith<IllegalArgumentException> { TerminalPutChunkRpc.putChunk(session, "", 0uL, "t1") }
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
