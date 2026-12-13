package dev.herdr.sdk.session

import dev.herdr.sdk.rpc.generated.OptionalNullableString
import dev.herdr.sdk.rpc.generated.TemplatesRpc
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TemplatesRpcTest {
    @Test
    fun templatesListSendsOfficialMethodAndDecodesTypedResult(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    when (request.getValue("method").jsonPrimitive.content) {
                        "hello" -> {
                            plainResult(id, """{"generation":1,"framed":false}""")
                        }

                        "templates.list" -> {
                            assertEquals(emptyMap(), request.getValue("params").jsonObject)
                            plainResult(id, templatesListResult())
                        }

                        else -> {
                            error("Unexpected RPC method")
                        }
                    }
                }
            val session = HerdrSession.connect(transport)
            try {
                val result = TemplatesRpc.list(session)
                assertEquals(2, result.templates.size)
                val review = result.templates[0]
                assertEquals("review", review.name)
                assertEquals("Review changes", review.description)
                assertEquals("review --task", review.command)
                assertEquals(OptionalNullableString.Null, review.error)
                assertEquals("true", review.additionalProperties.getValue("future").toString())
                assertEquals(OptionalNullableString.Omitted, result.templates[1].error)
                assertEquals("1", result.additionalProperties.getValue("serverExtension").toString())
            } finally {
                session.close()
            }
        }

    @Test
    fun templatesListRejectsMissingRequiredFieldWithFieldName(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive
                            .content
                            .toLong()
                    when (request.getValue("method").jsonPrimitive.content) {
                        "hello" -> plainResult(id, """{"generation":1,"framed":false}""")
                        "templates.list" -> plainResult(id, """{"templates":[{"name":"incomplete","command":"run"}]}""")
                        else -> error("Unexpected RPC method")
                    }
                }
            val session = HerdrSession.connect(transport)
            try {
                val failure = assertFailsWith<IllegalArgumentException> { TemplatesRpc.list(session) }
                assertTrue(failure.message.orEmpty().contains("description"))
            } finally {
                session.close()
            }
        }
}

private fun templatesListResult(): String =
    buildJsonObject {
        put(
            "templates",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("name", "review")
                        put("description", "Review changes")
                        put("command", "review --task")
                        put("error", JsonNull)
                        put("future", true)
                    },
                )
                add(
                    buildJsonObject {
                        put("name", "build")
                        put("description", "Build project")
                        put("command", "build")
                    },
                )
            },
        )
        put("serverExtension", 1)
    }.toString()
