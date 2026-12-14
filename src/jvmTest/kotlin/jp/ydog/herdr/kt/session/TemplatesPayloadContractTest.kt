package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.rpc.generated.OptionalNullableString
import jp.ydog.herdr.kt.rpc.generated.TemplatesRpc
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TemplatesPayloadContractTest {
    @Test
    fun decodesAllTemplateFieldsAndExtensions() =
        runBlocking {
            withTemplatesResponse(
                """{"templates":[{"name":"review","description":"Review",""" +
                    """"command":"go","error":"broken","extra":3},""" +
                    """{"name":"ok","description":"","command":"","error":null},""" +
                    """{"name":"none","description":"","command":""}],"extension":true}""",
            ) { session ->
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
    fun rejectsInvalidResultsAndRequiredFields() =
        runBlocking {
            val invalid =
                listOf(
                    "null",
                    "[]",
                    "{}",
                    """{"templates":null}""",
                    """{"templates":{}}""",
                    """{"templates":[null]}""",
                    """{"templates":[{}]}""",
                    """{"templates":[{"description":"d","command":"c"}]}""",
                    """{"templates":[{"name":"n","command":"c"}]}""",
                    """{"templates":[{"name":"n","description":"d"}]}""",
                    """{"templates":[{"name":1,"description":"d","command":"c"}]}""",
                    """{"templates":[{"name":"n","description":false,"command":"c"}]}""",
                    """{"templates":[{"name":"n","description":"d","command":null}]}""",
                    """{"templates":[{"name":"n","description":"d","command":"c","error":1}]}""",
                )
            for (result in invalid) {
                withTemplatesResponse(result) { session ->
                    assertFailsWith<IllegalArgumentException>(result) { TemplatesRpc.list(session) }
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
                        assertEquals(emptyMap(), request.getValue("params").jsonObject)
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
