package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.compat.herdrapp.DocumentSource
import jp.ydog.herdr.kt.compat.herdrapp.HerdrAppLayout
import jp.ydog.herdr.kt.compat.herdrapp.LayoutNode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class HerdrAppLayoutLoaderTest {
    @Test
    fun readsOnlyListAndDocumentWithExactMachineSelector() =
        runBlocking {
            for (machine in listOf(null, "peer")) {
                val seen = mutableListOf<Pair<String, String>>()
                val session =
                    HerdrSession.connect(
                        ScriptedTransport { request, _ ->
                            val id = request.requestId()
                            val method = request.methodName()
                            if (method == "hello") {
                                plainResult(id, helloResult())
                            } else {
                                seen.add(method to request.getValue("params").toString())
                                when (method) {
                                    "terminal.list" -> {
                                        plainResult(id, """{"terminals":[],"machines":[],"hidden_finished":0}""")
                                    }

                                    "doc.get" -> {
                                        plainResult(id, """{"value":{},"version":1}""")
                                    }

                                    else -> {
                                        error("Unexpected write: $method")
                                    }
                                }
                            }
                        },
                    )
                try {
                    assertEquals(DocumentSource.SUPPORTED, HerdrAppLayout.load(session, machine).source)
                    val doc =
                        if (machine == null) """{"name":"herdr-app"}""" else """{"name":"herdr-app","on":"peer"}"""
                    assertEquals(listOf("terminal.list" to """{"all":true}""", "doc.get" to doc), seen)
                } finally {
                    session.close()
                }
            }
        }

    @Test
    fun routesMachineSelectorsAndTombstones() =
        runBlocking {
            for ((selector, address) in listOf("abc" to "peer/t1", "peer" to "peer/t1", "c1" to "t1", "n1" to "t1")) {
                for (tombstone in listOf(false, true)) {
                    val seen = mutableListOf<Pair<String, String>>()
                    val session = HerdrSession.connect(routingTransport(address, tombstone, seen))
                    try {
                        val snapshot = HerdrAppLayout.load(session, selector)
                        assertEquals(
                            listOf(
                                "terminal.list" to """{"all":true}""",
                                "doc.get" to
                                    """{"name":"herdr-app","on":"$selector"}""",
                            ),
                            seen,
                        )
                        if (tombstone) {
                            assertEquals(DocumentSource.ABSENT, snapshot.source)
                            assertEquals(
                                address,
                                snapshot.spaces
                                    .single()
                                    .labelOnlyTerminals
                                    .single()
                                    .address,
                            )
                        } else {
                            val pane =
                                assertIs<LayoutNode.TerminalPane>(
                                    snapshot.spaces
                                        .single()
                                        .tabs
                                        .single()
                                        .root,
                                )
                            assertEquals(address, pane.terminal?.address)
                        }
                    } finally {
                        session.close()
                    }
                }
            }
        }

    private fun routingTransport(
        address: String,
        tombstone: Boolean,
        seen: MutableList<Pair<String, String>>,
    ): ScriptedTransport =
        ScriptedTransport { request, _ ->
            val id = request.requestId()
            val method = request.methodName()
            if (method == "hello") {
                plainResult(id, helloResult())
            } else {
                seen.add(method to request.getValue("params").toString())
                when (method) {
                    "terminal.list" -> {
                        plainResult(
                            id,
                            """{"terminals":[
                                {"address":"$address","labels":{"herdr.space":"s"},"argv":[],"cwd":"/",
                                "state":"live","created_ms":0,"screen":"","cols":80,"rows":24}],
                                "machines":[{"name":"peer","id":"abc","target":"x","host":"x",
                                "version":"x","state":"connected"}],"hidden_finished":0}""".replace("\n", ""),
                        )
                    }

                    "doc.get" -> {
                        val value =
                            if (tombstone) {
                                "null"
                            } else {
                                """{"spaces":[{"id":"s","tabs":[
                                    {"id":"t","root":{"id":"p","type":"block","content":{"terminal":"t1"}}}]}]}"""
                            }
                        plainResult(id, """{"value":$value,"version":1}""".replace("\n", ""))
                    }

                    else -> {
                        error("Unexpected method: $method")
                    }
                }
            }
        }

    @Test
    fun propagatesBothRpcFailures() =
        runBlocking {
            for (failed in listOf("terminal.list", "doc.get")) {
                val seen = mutableListOf<String>()
                val session =
                    HerdrSession.connect(
                        ScriptedTransport { request, _ ->
                            val id = request.requestId()
                            val method = request.methodName()
                            if (method == "hello") {
                                plainResult(id, helloResult())
                            } else {
                                seen.add(method)
                                when {
                                    method == failed -> {
                                        jsonLine(
                                            """{"jsonrpc":"2.0","id":$id,
                                            "error":{"code":-32601,"message":"failed",
                                            "data":{"detail":"reason"}}}""".replace("\n", ""),
                                        )
                                    }

                                    method == "terminal.list" -> {
                                        plainResult(id, """{"terminals":[],"machines":[],"hidden_finished":0}""")
                                    }

                                    else -> {
                                        error("Unexpected method: $method")
                                    }
                                }
                            }
                        },
                    )
                try {
                    val error = assertFailsWith<RpcException> { HerdrAppLayout.load(session) }
                    assertEquals(-32601, error.code)
                    assertEquals("failed", error.message)
                    assertEquals(Json.parseToJsonElement("""{"detail":"reason"}"""), error.data)
                    val expected =
                        if (failed == "terminal.list") listOf("terminal.list") else listOf("terminal.list", "doc.get")
                    assertEquals(expected, seen)
                } finally {
                    session.close()
                }
            }
        }
}
