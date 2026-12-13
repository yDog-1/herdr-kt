package dev.herdr.sdk.session

import dev.herdr.sdk.rpc.generated.DocGetRpc
import dev.herdr.sdk.rpc.generated.FileReadRpc
import dev.herdr.sdk.rpc.generated.FileWriteRpc
import dev.herdr.sdk.rpc.generated.OptionalNullable
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DocGetRpcTest {
    @Test
    fun getSendsOnlySuppliedParametersAndDecodesAnyJsonValue(): Unit =
        runBlocking {
            var seenParams: JsonObject? = null
            val session =
                HerdrSession.connect(
                    ScriptedTransport { request, _ ->
                        val id = request.requestId()
                        when (request.methodName()) {
                            "hello" -> {
                                plainResult(id, """{"generation":1,"framed":false}""")
                            }

                            "doc.get" -> {
                                seenParams = request.getValue("params").jsonObject
                                plainResult(id, """{"value":{"nested":[1,true,null]},"version":7,"future":1}""")
                            }

                            else -> {
                                error("Unexpected RPC method")
                            }
                        }
                    },
                )
            try {
                val result = DocGetRpc.get(session, name = "notes")
                val params = assertNotNull(seenParams)
                assertEquals(setOf("name"), params.keys)
                assertEquals("notes", params.getValue("name").jsonPrimitive.content)
                assertEquals("""{"nested":[1,true,null]}""", result.value.toString())
                assertEquals(7uL, result.version)
                assertEquals("1", result.additionalProperties.getValue("future").toString())
            } finally {
                session.close()
            }
        }

    @Test
    fun getDistinguishesOmittedNullAndSuppliedRemote(): Unit =
        runBlocking {
            val seen = mutableListOf<String>()
            val session =
                HerdrSession.connect(
                    ScriptedTransport { request, _ ->
                        val id = request.requestId()
                        when (request.methodName()) {
                            "hello" -> {
                                plainResult(id, """{"generation":1,"framed":false}""")
                            }

                            "doc.get" -> {
                                seen += request.getValue("params").toString()
                                plainResult(id, VERSION_ONLY)
                            }

                            else -> {
                                error("Unexpected RPC method")
                            }
                        }
                    },
                )
            try {
                DocGetRpc.get(session, name = "notes")
                DocGetRpc.get(session, name = "notes", on = OptionalNullable.Null)
                DocGetRpc.get(session, name = "notes", on = OptionalNullable.Value("laptop"))
                assertEquals(
                    listOf(
                        """{"name":"notes"}""",
                        """{"name":"notes","on":null}""",
                        """{"name":"notes","on":"laptop"}""",
                    ),
                    seen,
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun getRejectsMissingRequiredResultField(): Unit =
        runBlocking {
            val session = HerdrSession.connect(transportReplying("doc.get", """{"version":7}"""))
            try {
                val failure = assertFailsWith<IllegalArgumentException> { DocGetRpc.get(session, name = "notes") }
                assertTrue(failure.message.orEmpty().contains("value"))
            } finally {
                session.close()
            }
        }
}

class FileRpcTest {
    @Test
    fun readEncodesUnsignedOptionalParametersAndDecodesCounters(): Unit =
        runBlocking {
            var seenParams: JsonObject? = null
            val session =
                HerdrSession.connect(
                    ScriptedTransport { request, _ ->
                        val id = request.requestId()
                        when (request.methodName()) {
                            "hello" -> {
                                plainResult(id, """{"generation":1,"framed":false}""")
                            }

                            "file.read" -> {
                                seenParams = request.getValue("params").jsonObject
                                plainResult(id, """{"text":"alpha\n","first":1,"last":2,"lines":2}""")
                            }

                            else -> {
                                error("Unexpected RPC method")
                            }
                        }
                    },
                )
            try {
                val result =
                    FileReadRpc.read(
                        session,
                        path = "/tmp/notes.txt",
                        cwd = OptionalNullable.Null,
                        limit = OptionalNullable.Value(12uL),
                    )
                val params = assertNotNull(seenParams)
                assertEquals(setOf("path", "cwd", "limit"), params.keys)
                assertEquals("/tmp/notes.txt", params.getValue("path").jsonPrimitive.content)
                assertEquals("null", params.getValue("cwd").toString())
                val limit = params.getValue("limit").jsonPrimitive
                assertFalse(limit.isString, "limit must be a JSON number, not a string")
                assertEquals("12", limit.content)
                assertEquals("alpha\n", result.text)
                assertEquals(1uL, result.first)
                assertEquals(2uL, result.last)
                assertEquals(2uL, result.lines)
            } finally {
                session.close()
            }
        }

    @Test
    fun writeSendsRequiredStringsAndDecodesByteCount(): Unit =
        runBlocking {
            var seenParams: JsonObject? = null
            val session =
                HerdrSession.connect(
                    ScriptedTransport { request, _ ->
                        val id = request.requestId()
                        when (request.methodName()) {
                            "hello" -> {
                                plainResult(id, """{"generation":1,"framed":false}""")
                            }

                            "file.write" -> {
                                seenParams = request.getValue("params").jsonObject
                                plainResult(id, """{"path":"/tmp/notes.txt","bytes":4}""")
                            }

                            else -> {
                                error("Unexpected RPC method")
                            }
                        }
                    },
                )
            try {
                val result = FileWriteRpc.write(session, path = "/tmp/notes.txt", data = "YWJjZA==")
                assertEquals(
                    """{"data":"YWJjZA==","path":"/tmp/notes.txt"}""",
                    seenParams.toString(),
                )
                assertEquals("/tmp/notes.txt", result.path)
                assertEquals(4uL, result.bytes)
            } finally {
                session.close()
            }
        }

    @Test
    fun readRejectsMissingRequiredResultField(): Unit =
        runBlocking {
            val session = HerdrSession.connect(transportReplying("file.read", """{"first":1,"last":1,"lines":0}"""))
            try {
                val failure =
                    assertFailsWith<IllegalArgumentException> {
                        FileReadRpc.read(session, path = "/tmp/notes.txt")
                    }
                assertTrue(failure.message.orEmpty().contains("text"))
            } finally {
                session.close()
            }
        }
}

internal fun JsonObject.requestId(): Long = getValue("id").jsonPrimitive.content.toLong()

internal fun JsonObject.methodName(): String = getValue("method").jsonPrimitive.content

internal fun transportReplying(
    method: String,
    result: String,
): ScriptedTransport =
    ScriptedTransport { request, _ ->
        val id = request.requestId()
        when (request.methodName()) {
            "hello" -> plainResult(id, """{"generation":1,"framed":false}""")
            method -> plainResult(id, result)
            else -> error("Unexpected RPC method")
        }
    }

private const val VERSION_ONLY = """{"value":null,"version":7}"""
