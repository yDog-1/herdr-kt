package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.rpc.generated.OptionalNullableString
import jp.ydog.herdr.kt.rpc.generated.TemplatesRpc
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TemplatesPayloadContractTest {
    private val fixture =
        Json
            .parseToJsonElement(
                requireNotNull(javaClass.getResource("/contracts/templates-list.json"))
                    .readText(),
            ).jsonObject

    @Test
    fun decodesAllTemplateFieldsAndExtensions() =
        runBlocking {
            withTemplatesResponse(fixture.getValue("validResult").toString()) { session ->
                val result = TemplatesRpc.list(session)
                assertEquals(listOf("review", "ok", "none"), result.templates.map { it.name })
                assertEquals("Review", result.templates[0].description)
                assertEquals("go", result.templates[0].command)
                assertEquals(OptionalNullableString.Value("broken"), result.templates[0].error)
                assertEquals(
                    "3",
                    result.templates[0]
                        .additionalProperties
                        .getValue("extra")
                        .toString(),
                )
                assertEquals(OptionalNullableString.Null, result.templates[1].error)
                assertEquals(OptionalNullableString.Omitted, result.templates[2].error)
                assertEquals("true", result.additionalProperties.getValue("extension").toString())
            }
        }

    @Test
    fun decodesEmptyTemplates() =
        runBlocking {
            withTemplatesResponse(fixture.getValue("emptyResult").toString()) { session ->
                assertEquals(emptyList(), TemplatesRpc.list(session).templates)
            }
        }

    @Test
    fun rejectsInvalidResultsAndRequiredFields() =
        runBlocking {
            for (result in fixture.getValue("invalidResults").jsonArray) {
                withTemplatesResponse(result.toString()) { session ->
                    assertFailsWith<IllegalArgumentException>(result.toString()) { TemplatesRpc.list(session) }
                }
            }
        }

    @Test
    fun exposesJsonRpcErrorEnvelope() =
        runBlocking {
            withTemplatesResponse("", error = true) { session ->
                val failure = assertFailsWith<RpcException> { TemplatesRpc.list(session) }
                assertEquals(-32603, failure.code)
                assertEquals("failure", failure.message)
                assertEquals(
                    "detail",
                    failure.data!!
                        .jsonObject
                        .getValue("kind")
                        .jsonPrimitive.content,
                )
            }
        }

    private suspend fun withTemplatesResponse(
        result: String,
        error: Boolean = false,
        block: suspend (HerdrSession) -> Unit,
    ) {
        val transport =
            ScriptedTransport { request, _ ->
                val id =
                    request
                        .getValue("id")
                        .jsonPrimitive.content
                        .toLong()
                when (request.getValue("method").jsonPrimitive.content) {
                    "hello" -> {
                        plainResult(id, helloResult())
                    }

                    "templates.list" -> {
                        assertEquals("2.0", request.getValue("jsonrpc").jsonPrimitive.content)
                        assertEquals(fixture.getValue("params"), request.getValue("params"))
                        assertEquals(setOf("jsonrpc", "id", "method", "params"), request.keys)
                        if (error) {
                            jsonLine(
                                """{"jsonrpc":"2.0","id":$id,"error":{"code":-32603,"message":"failure",""" +
                                    """"data":{"kind":"detail"}}}""",
                            )
                        } else {
                            plainResult(id, result)
                        }
                    }

                    else -> {
                        error("Unexpected RPC method")
                    }
                }
            }
        val session = HerdrSession.connect(transport)
        try {
            block(session)
        } finally {
            session.close()
        }
    }
}
