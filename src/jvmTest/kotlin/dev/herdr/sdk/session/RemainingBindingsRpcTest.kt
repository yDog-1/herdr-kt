package dev.herdr.sdk.session

import dev.herdr.sdk.rpc.generated.HelloRpc
import dev.herdr.sdk.rpc.generated.MachineAddRpc
import dev.herdr.sdk.rpc.generated.MachineConnectRpc
import dev.herdr.sdk.rpc.generated.MachineRenameRpc
import dev.herdr.sdk.rpc.generated.MachineRmRpc
import dev.herdr.sdk.rpc.generated.Optional
import dev.herdr.sdk.rpc.generated.OptionalNullable
import dev.herdr.sdk.rpc.generated.ServerRestartRpc
import dev.herdr.sdk.rpc.generated.ServerStopRpc
import dev.herdr.sdk.rpc.generated.TerminalPutAbortRpc
import dev.herdr.sdk.rpc.generated.TerminalPutBeginRpc
import dev.herdr.sdk.rpc.generated.TerminalPutChunkRpc
import dev.herdr.sdk.rpc.generated.TerminalPutFinishRpc
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val HELLO_RESULT =
    """{"generation":1,"framed":false,"version":"0.1.23","core":{"id":"core-id","name":"core-name"},""" +
        """"methods":["hello","server.status"],"features":["framed","attach"]}"""

private suspend fun connectedSession(onRequest: suspend (JsonObject) -> ByteArray?): HerdrSession =
    HerdrSession.connect(
        ScriptedTransport { request, _ ->
            if (request.methodName() == "hello") {
                plainResult(request.requestId(), HELLO_RESULT)
            } else {
                onRequest(request)
            }
        },
    )

class HelloRpcTest {
    @Test
    fun resultDecodesTheNegotiatedHelloWithoutCallingCore() =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    check(request.methodName() == "hello")
                    plainResult(request.requestId(), HELLO_RESULT)
                }
            val session = HerdrSession.connect(transport)
            try {
                val hello = HelloRpc.result(session)
                assertEquals(1u, hello.generation)
                assertEquals("0.1.23", hello.version)
                assertEquals("core-id", hello.core.id)
                assertEquals("core-name", hello.core.name)
                assertEquals(listOf("hello", "server.status"), hello.methods)
                assertEquals(listOf("framed", "attach"), hello.features)
                assertFalse(hello.framed)
                assertEquals(OptionalNullable.Omitted, hello.keepsRunningAfterLogout)
                assertEquals(OptionalNullable.Omitted, hello.loginSession)
                assertEquals(listOf("hello"), transport.sentMethods)
            } finally {
                session.close()
            }
        }

    @Test
    fun connectRejectsAHelloThatBreaksTheTypedContract() =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    plainResult(request.requestId(), """{"generation":1,"framed":false}""")
                }
            val failure = assertFailsWith<SessionException> { HerdrSession.connect(transport) }
            assertTrue(
                failure.message.orEmpty().contains("pinned contract"),
                "unexpected message: ${failure.message}",
            )
            assertTrue(transport.closed)
        }

    @Test
    fun connectRejectsATypedHelloMismatchInFramedMode() =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    plainResult(request.requestId(), """{"generation":1,"framed":true}""")
                }
            val failure = assertFailsWith<SessionException> { HerdrSession.connect(transport, framed = true) }
            assertTrue(
                failure.message.orEmpty().contains("pinned contract"),
                "unexpected message: ${failure.message}",
            )
            assertFalse(failure is RpcOutcomeUnknownException)
            assertTrue(transport.closed)
        }

    @Test
    fun rawHelloCallIsRefusedWithTheNegotiationReason() =
        runBlocking {
            val session = connectedSession { error("hello must not be called twice") }
            try {
                val failure = assertFailsWith<UnsupportedRpcMethodException> { session.call("hello") }
                assertEquals("hello", failure.method)
                assertTrue(failure.message.orEmpty().contains("HelloRpc.result"))
            } finally {
                session.close()
            }
        }
}

class UnsupportedRpcMethodTest {
    @Test
    fun eventAndAttachCallsAreRefusedWithTheirStatedReason() =
        runBlocking {
            val reasons =
                mapOf(
                    "events.subscribe" to "event streams",
                    "terminal.attach" to "logical channel",
                )
            val session = connectedSession { request -> error("unexpected RPC ${request.methodName()}") }
            try {
                for ((method, expected) in reasons) {
                    val failure = assertFailsWith<UnsupportedRpcMethodException> { session.call(method) }
                    assertEquals(method, failure.method)
                    assertTrue(
                        failure.message.orEmpty().contains(expected),
                        "unexpected message for $method: ${failure.message}",
                    )
                }
            } finally {
                session.close()
            }
        }
}

class RemainingBindingsRpcTest {
    @Test
    fun putChunkBindingsSendWireNamesAndDecodeTypedResults() =
        runBlocking {
            val seen = mutableListOf<Pair<String, JsonObject>>()
            val session =
                connectedSession { request ->
                    val method = request.methodName()
                    seen += method to request.getValue("params").jsonObject
                    when (method) {
                        "terminal.put_begin" -> plainResult(request.requestId(), """{"transfer":"piece-1"}""")
                        "terminal.put_chunk" -> plainResult(request.requestId(), """{"bytes":4}""")
                        "terminal.put_finish" -> plainResult(request.requestId(), """{"path":"notes","bytes":4}""")
                        "terminal.put_abort" -> plainResult(request.requestId(), "{}")
                        else -> error("unexpected RPC $method")
                    }
                }
            try {
                val begun =
                    TerminalPutBeginRpc.putBegin(
                        session,
                        bytes = 4uL,
                        name = "notes",
                        terminal = "t7",
                        transfer = "piece-1",
                    )
                assertEquals("piece-1", begun.transfer)
                val piece = TerminalPutChunkRpc.putChunk(session, data = "YWJjZA==", offset = 0uL, transfer = "piece-1")
                assertEquals(4uL, piece.bytes)
                val finished = TerminalPutFinishRpc.putFinish(session, transfer = "piece-1")
                assertEquals(4uL, finished.bytes)
                assertEquals("notes", finished.path)
                TerminalPutAbortRpc.putAbort(session, transfer = "piece-1")
            } finally {
                session.close()
            }
            assertEquals(
                listOf(
                    "terminal.put_begin",
                    "terminal.put_chunk",
                    "terminal.put_finish",
                    "terminal.put_abort",
                ),
                seen.map { (method, _) -> method },
            )
            assertEquals(setOf("bytes", "name", "terminal", "transfer"), seen[0].second.keys)
            assertEquals(setOf("data", "offset", "transfer"), seen[1].second.keys)
            assertEquals(setOf("transfer"), seen[2].second.keys)
            assertEquals(setOf("transfer"), seen[3].second.keys)
        }

    @Test
    fun machineAddSendsThePinnedSessionParameterForTheRenamedArgument() =
        runBlocking {
            var seen: JsonObject? = null
            val session =
                connectedSession { request ->
                    check(request.methodName() == "machine.add")
                    seen = request.getValue("params").jsonObject
                    plainResult(request.requestId(), ADDED_MACHINE_RESULT)
                }
            try {
                val machine =
                    MachineAddRpc.add(
                        session,
                        name = OptionalNullable.Value("dev"),
                        sessionName = OptionalNullable.Value("work"),
                        target = OptionalNullable.Value("vps"),
                        temporary = Optional.Value(true),
                        via = OptionalNullable.Omitted,
                    )
                assertEquals("dev", machine.name)
                assertEquals("vps", machine.target)
            } finally {
                session.close()
            }
            val params = checkNotNull(seen)
            assertEquals("work", params.getValue("session").jsonPrimitive.content)
            assertFalse("sessionName" in params)
            assertEquals(setOf("name", "session", "target", "temporary"), params.keys)
            assertEquals(JsonPrimitive(true), params.getValue("temporary"))
        }

    @Test
    fun lifecycleBindingsDecodeStopResultAndSendOnlySuppliedEnvironment() =
        runBlocking {
            val seen = mutableListOf<Pair<String, JsonObject>>()
            val session =
                connectedSession { request ->
                    val method = request.methodName()
                    seen += method to request.getValue("params").jsonObject
                    plainResult(request.requestId(), """{"stopped":true}""")
                }
            try {
                assertTrue(ServerStopRpc.stop(session).stopped)
                assertTrue(ServerRestartRpc.restart(session).stopped)
                assertTrue(
                    ServerRestartRpc
                        .restart(session, environment = OptionalNullable.Value(mapOf("PATH" to "/usr/bin")))
                        .stopped,
                )
                assertTrue(ServerRestartRpc.restart(session, environment = OptionalNullable.Null).stopped)
            } finally {
                session.close()
            }
            assertEquals(
                listOf("server.stop", "server.restart", "server.restart", "server.restart"),
                seen.map { it.first },
            )
            assertTrue(seen[0].second.isEmpty())
            assertTrue(seen[1].second.isEmpty(), "an omitted environment must not be sent")
            assertEquals(
                """{"PATH":"/usr/bin"}""",
                seen[2].second.getValue("environment").toString(),
            )
            assertEquals("null", seen[3].second.getValue("environment").toString())
        }

    @Test
    fun machineBindingsSendNamesAndDecodeViews() =
        runBlocking {
            val seen = mutableListOf<Pair<String, JsonObject>>()
            val session =
                connectedSession { request ->
                    val method = request.methodName()
                    seen += method to request.getValue("params").jsonObject
                    when (method) {
                        "machine.connect" -> plainResult(request.requestId(), MACHINE_VIEW_RESULT)
                        "machine.rename" -> plainResult(request.requestId(), MACHINE_RESULT)
                        "machine.rm" -> plainResult(request.requestId(), """{"removed":"old"}""")
                        else -> error("unexpected RPC $method")
                    }
                }
            try {
                val view = MachineConnectRpc.connect(session, machine = "dev")
                assertEquals("dev", view.name)
                assertEquals("online", view.state)
                assertEquals("old", MachineRenameRpc.rename(session, machine = "dev", newName = "old").name)
                assertEquals("old", MachineRmRpc.rm(session, machine = "old").removed)
            } finally {
                session.close()
            }
            assertEquals(listOf("machine.connect", "machine.rename", "machine.rm"), seen.map { it.first })
            assertEquals("dev", paramsValue(seen[0].second, "machine"))
            assertEquals("dev", paramsValue(seen[1].second, "machine"))
            assertEquals("old", paramsValue(seen[1].second, "new_name"))
            assertEquals("old", paramsValue(seen[2].second, "machine"))
        }
}

private fun paramsValue(
    params: JsonObject,
    name: String,
): String = params.getValue(name).jsonPrimitive.content

private const val ADDED_MACHINE_RESULT =
    """{"name":"dev","target":"vps","id":"machine-id","host":"vps-host","version":"0.1.23",""" +
        """"session":null,"temporary":false,"via":false}"""

private const val MACHINE_RESULT =
    """{"name":"old","target":"vps","id":"machine-id","host":"vps-host","version":"0.1.23",""" +
        """"session":null,"temporary":false,"via":false}"""

private const val MACHINE_VIEW_RESULT =
    """{"name":"dev","target":"vps","id":"machine-id","host":"vps-host","version":"0.1.23",""" +
        """"state":"online","since_ms":10,"session":null,"temporary":false}"""
