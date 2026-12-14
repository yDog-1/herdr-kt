package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.rpc.generated.CoreInfo
import jp.ydog.herdr.kt.rpc.generated.EventsSubscribeRpc
import jp.ydog.herdr.kt.rpc.generated.FirstMessage
import jp.ydog.herdr.kt.rpc.generated.Foreground
import jp.ydog.herdr.kt.rpc.generated.HelloResult
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.LoginSession
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.RpcDiscoverRpc
import jp.ydog.herdr.kt.rpc.generated.ServerRestartRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStopRpc
import jp.ydog.herdr.kt.rpc.generated.Status
import jp.ydog.herdr.kt.rpc.generated.StopResult
import jp.ydog.herdr.kt.rpc.generated.SubscribeResult
import jp.ydog.herdr.kt.rpc.generated.Terminal
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class ServerRpcPayloadContractTest {
    private val fixture =
        json(checkNotNull(javaClass.getResource("/contracts/server-rpc.json")).readText()).jsonObject
    private val nil = OptionalNullable.Null
    private val minimalHello = HelloResult(1u, "0.1.23", CoreInfo("i", "desk"), false, emptyList(), emptyList())
    private val fullHello =
        HelloResult(
            1u,
            "0.1.23",
            CoreInfo("opaque:/id", "café", mapOf("tag" to JsonPrimitive(true))),
            true,
            listOf("hello", "server.stop"),
            listOf("future_feature"),
            keepsRunningAfterLogout = OptionalNullable.Value(false),
            loginSession =
                OptionalNullable
                    .Value(
                        LoginSession(0u, UInt.MAX_VALUE, OptionalNullable.Value(true), mapOf("tag" to json("[null]"))),
                    ),
            logoutLingerUser = OptionalNullable.Value("worker"),
            additionalProperties = mapOf("extension" to json("""{"new":7}""")),
        )

    @Test
    fun helloEncodesParamsAndDecodesNegotiatedResult() =
        runBlocking {
            val cases = cases("hello")
            val minimal = ScriptedTransport { request, _ -> cases.reply("omitted", request, cases.result("minimal")) }
            HelloRpc.connect(minimal).useSession { assertEquals(minimalHello, HelloRpc.result(it)) }
            val plain =
                ScriptedTransport { request, _ ->
                    cases.reply("defaultsAndNulls", request, cases.result("nulls"))
                }
            HelloRpc.connect(plain, nil, nil, Optional.Value(emptyList()), Optional.Value(false), nil).useSession {
                assertEquals(
                    minimalHello.copy(keepsRunningAfterLogout = nil, loginSession = nil, logoutLingerUser = nil),
                    HelloRpc.result(it),
                )
            }
            val framed = ScriptedTransport { request, _ -> cases.reply("peer", request, cases.result("full")) }
            val peer = CoreInfo("opaque-peer", "builder", mapOf("tag" to json("[true]")))
            HelloRpc
                .connect(
                    framed,
                    OptionalNullable.Value("desk"),
                    OptionalNullable.Value(peer),
                    Optional.Value(listOf("resize_notifications", "future_feature")),
                    Optional.Value(true),
                    OptionalNullable.Value(1u),
                ).useSession { assertEquals(fullHello, HelloRpc.result(it)) }
            for ((id, generation) in mapOf("zero" to 0u, "max" to UInt.MAX_VALUE)) {
                val refused =
                    ScriptedTransport { request, _ ->
                        cases.assertRequest(id, request)
                        val rpcId = request.getValue("id").jsonPrimitive.long
                        jsonLine(
                            """{"jsonrpc":"2.0","id":$rpcId,"error":{"code":-32000,""" +
                                """"message":"unsupported_generation","data":{"kind":"unsupported_generation"}}}""",
                        )
                    }
                val failure =
                    assertFailsWith<RpcException> {
                        HelloRpc.connect(refused, generation = OptionalNullable.Value(generation)).close()
                    }
                assertEquals(-32000, failure.code)
                assertEquals(json("""{"kind":"unsupported_generation"}"""), failure.data)
            }
        }

    @Test
    fun helloDecodesWidthBoundariesAndRejectsInvalidResults() {
        val cases = cases("hello")
        val zero =
            minimalHello.copy(
                generation = 0u,
                version = "v",
                loginSession = OptionalNullable.Value(LoginSession(UInt.MAX_VALUE, 0u)),
            )
        val max =
            minimalHello.copy(
                generation = UInt.MAX_VALUE,
                version = "v",
                loginSession = OptionalNullable.Value(LoginSession(0u, 0u, nil)),
            )
        assertEquals(zero, HelloRpc.decode(cases.result("loginWithoutGui")))
        assertEquals(max, HelloRpc.decode(cases.result("loginNullGui")))
        for (bad in cases.invalidResults()) {
            assertFailsWith<IllegalArgumentException>(bad.toString()) { HelloRpc.decode(bad) }
        }
    }

    @Test
    fun eventsEncodesFiltersAndDecodesSnapshot() =
        runBlocking {
            val cases = cases("events.subscribe")
            cases.withReply("omitted", cases.result("minimal")) {
                assertEquals(SubscribeResult(0u, emptyList()), EventsSubscribeRpc.subscribe(it))
            }
            cases.withReply("defaultsAndNulls", cases.result("plain")) {
                val plain =
                    EventsSubscribeRpc.subscribe(
                        it,
                        nil,
                        Optional.Value(emptyList()),
                        Optional.Value(emptyMap()),
                        nil,
                    )
                assertEquals(SubscribeResult(1u, listOf(plainTerminal()), nil), plain)
            }
            cases.withReply("filters", cases.result("framed"), framed = true) {
                val snapshot =
                    EventsSubscribeRpc.subscribe(
                        it,
                        OptionalNullable.Value("t1"),
                        Optional.Value(listOf("jobs.*", "app")),
                        Optional.Value(mapOf("team" to "red", "role" to "café")),
                        OptionalNullable.Value("peer/t7"),
                    )
                assertEquals(
                    SubscribeResult(
                        ULong.MAX_VALUE,
                        listOf(fullTerminal()),
                        OptionalNullable.Value(UInt.MAX_VALUE),
                        mapOf("extra" to JsonPrimitive("preserved")),
                    ),
                    snapshot,
                )
                assertNotNull(it.stream(UInt.MAX_VALUE))
            }
        }

    @Test
    fun eventsRejectsInvalidSnapshots() =
        runBlocking {
            val cases = cases("events.subscribe")
            val terminal =
                cases
                    .result("plain")
                    .jsonObject
                    .getValue("terminals")
                    .jsonArray
                    .single()
                    .jsonObject
            val baseline = JsonObject(terminal.filterValues { it != JsonNull })
            val malformedTerminals =
                invalidObjects(baseline, cases.fields("invalidTerminalFields")).map {
                    json("""{"seq":1,"terminals":[$it]}""")
                }
            val invalid = cases.invalidResults()
            val routingFailures = invalid.filter { it !is JsonObject || "channel" in it }
            for (bad in routingFailures) {
                cases.withReply("omitted", bad) { session ->
                    val failure =
                        assertFailsWith<RpcOutcomeUnknownException>(bad.toString()) {
                            EventsSubscribeRpc.subscribe(session)
                        }
                    assertEquals("events.subscribe", failure.method)
                    assertEquals(true, session.isClosed)
                }
            }
            for (bad in (invalid - routingFailures.toSet()) + malformedTerminals) {
                cases.withReply("omitted", bad) { session ->
                    assertFailsWith<IllegalArgumentException>(bad.toString()) { EventsSubscribeRpc.subscribe(session) }
                }
            }
        }

    @Test
    fun restartEncodesEnvironmentAndDecodesStopResult() =
        runBlocking {
            val cases = cases("server.restart")
            cases.withReply("omitted", cases.result("minimal")) {
                assertEquals(StopResult(true), ServerRestartRpc.restart(it))
            }
            cases.withReply("null", cases.result("minimal")) {
                assertEquals(StopResult(true), ServerRestartRpc.restart(it, environment = nil))
            }
            val refused =
                ScriptedTransport { request, _ ->
                    val id = request.getValue("id").jsonPrimitive.long
                    if (request.getValue("method") == JsonPrimitive("hello")) {
                        plainResult(id, helloResult())
                    } else {
                        cases.assertRequest("missingPath", request)
                        jsonLine(
                            """{"jsonrpc":"2.0","id":$id,"error":{"code":-32602,""" +
                                """"message":"replacement environment must include PATH",""" +
                                """"data":{"kind":"invalid_params","hint":"see `hc schema`"}}}""",
                        )
                    }
                }
            HerdrSession.connect(refused).useSession { session ->
                val failure =
                    assertFailsWith<RpcException> {
                        ServerRestartRpc.restart(session, environment = OptionalNullable.Value(emptyMap()))
                    }
                assertEquals(-32602, failure.code)
                assertEquals("replacement environment must include PATH", failure.message)
                assertEquals(json("""{"kind":"invalid_params","hint":"see `hc schema`"}"""), failure.data)
            }
            cases.withReply("replacement", cases.result("future")) {
                val environment = mapOf("PATH" to "/bin", "PROOF" to "café=ready", "EMPTY" to "")
                assertEquals(
                    StopResult(false, mapOf("extension" to json("[null]"))),
                    ServerRestartRpc.restart(it, environment = OptionalNullable.Value(environment)),
                )
            }
            rejectsInvalidStopResult(cases) { ServerRestartRpc.restart(it) }
        }

    @Test
    fun stopSendsEmptyParamsAndRejectsInvalidResults() =
        runBlocking {
            val cases = cases("server.stop")
            cases.withReply("omitted", cases.result("minimal")) {
                assertEquals(StopResult(true), ServerStopRpc.stop(it))
            }
            cases.withReply("omitted", cases.result("future")) {
                val expected = StopResult(false, mapOf("extension" to json("""{"ready":true}""")))
                assertEquals(expected, ServerStopRpc.stop(it))
            }
            rejectsInvalidStopResult(cases) { ServerStopRpc.stop(it) }
        }

    @Test
    fun discoverSendsEmptyParamsAndPreservesOpenRpcDocument() =
        runBlocking {
            val cases = cases("rpc.discover")
            for (document in cases.validResults.values) {
                cases.withReply("omitted", document) { assertEquals(document, RpcDiscoverRpc.discover(it)) }
            }
            // The binding deliberately returns raw JsonElement; metaschema validation is independent and offline.
            for (invalid in cases.invalidResults()) {
                cases.withReply("omitted", invalid) { assertEquals(invalid, RpcDiscoverRpc.discover(it)) }
            }
        }

    private suspend fun rejectsInvalidStopResult(
        cases: ServerPayloadCases,
        call: suspend (HerdrSession) -> StopResult,
    ) {
        for (bad in cases.invalidResults()) {
            cases.withReply("omitted", bad) { session ->
                assertFailsWith<IllegalArgumentException>(bad.toString()) { call(session) }
            }
        }
    }

    private fun plainTerminal() =
        Terminal(
            "t7",
            emptyMap(),
            emptyList(),
            "/",
            "live",
            0u,
            "exact",
            0u,
            0u,
            exitCode = nil,
            finishedMs = nil,
            firstMessage = nil,
            foreground = nil,
            name = nil,
            parent = nil,
            pasteGapMs = nil,
            pid = nil,
            reason = nil,
            signal = nil,
            status = nil,
            statusMs = nil,
            stop = nil,
            submit = nil,
            template = nil,
        )

    private fun fullTerminal() =
        Terminal(
            "peer/t7",
            mapOf("role" to "café"),
            listOf("sh", "-c", "exit 7"),
            "/work",
            "future_state",
            ULong.MAX_VALUE,
            "inexact",
            UShort.MAX_VALUE,
            24u,
            dieWithParent = Optional.Value(true),
            exitCode = OptionalNullable.Value(Int.MIN_VALUE),
            finishedMs = OptionalNullable.Value(7u),
            firstMessage =
                OptionalNullable
                    .Value(FirstMessage(false, OptionalNullable.Value("no_submit"), nil, OptionalNullable.Value(0u))),
            foreground = OptionalNullable.Value(Foreground(Int.MAX_VALUE, "sh", listOf("sh"), "/tmp")),
            identity = Optional.Value("fixture"),
            keep = Optional.Value(true),
            name = OptionalNullable.Value("worker"),
            notify = Optional.Value(true),
            parent = OptionalNullable.Value("t1"),
            pasteGapMs = OptionalNullable.Value(3u),
            pid = OptionalNullable.Value(UInt.MAX_VALUE),
            reason = OptionalNullable.Value("future_reason"),
            records =
                Optional.Value(
                    mapOf("build" to Status("custom", progress = OptionalNullable.Value(UByte.MAX_VALUE))),
                ),
            reported = Optional.Value(true),
            rm = Optional.Value(true),
            signal = OptionalNullable.Value(9),
            status =
                OptionalNullable.Value(
                    Status(
                        "blocked",
                        app = Optional.Value("tool"),
                        kind = OptionalNullable.Value("permission"),
                        msg = Optional.Value("continue?"),
                        title = Optional.Value("Review"),
                        progress = OptionalNullable.Value(0u),
                    ),
                ),
            statusMs = OptionalNullable.Value(55u),
            stop = OptionalNullable.Value("esc"),
            submit = OptionalNullable.Value("enter"),
            template = OptionalNullable.Value("review"),
            title = Optional.Value("shell"),
            turn = Optional.Value(6u),
            additionalProperties = mapOf("tag" to json("[true,null]")),
        )

    private fun cases(method: String) = ServerPayloadCases(method, fixture.getValue(method).jsonObject)
}

private class ServerPayloadCases(
    private val method: String,
    private val fixture: JsonObject,
) {
    val validResults = fixture.getValue("validResults").jsonObject

    fun result(id: String): JsonElement = validResults.getValue(id)

    fun fields(key: String): List<JsonElement> = fixture.getValue(key).jsonArray

    fun invalidResults(): List<JsonElement> = invalidObjects(result("minimal").jsonObject, fields("invalidResults"))

    fun assertRequest(
        paramsId: String,
        request: JsonObject,
    ) {
        val id = request.getValue("id").jsonPrimitive.long
        val params = fixture.getValue("validParams").jsonObject.getValue(paramsId)
        assertEquals(json("""{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}"""), request)
    }

    fun reply(
        paramsId: String,
        request: JsonObject,
        result: JsonElement,
    ): ByteArray {
        assertRequest(paramsId, request)
        return plainResult(request.getValue("id").jsonPrimitive.long, result.toString())
    }

    suspend fun withReply(
        paramsId: String,
        result: JsonElement,
        framed: Boolean = false,
        block: suspend (HerdrSession) -> Unit,
    ) {
        val transport =
            ScriptedTransport { request, frame ->
                val id = request.getValue("id").jsonPrimitive.long
                if (request.getValue("method") == JsonPrimitive("hello")) {
                    plainResult(id, helloResult(framed = framed))
                } else if (framed) {
                    val outgoing = BinaryFrameCodec().feed(assertNotNull(frame)).single()
                    assertEquals(0u, outgoing.channel)
                    assertEquals(0u.toUByte(), outgoing.kind)
                    assertRequest(paramsId, request)
                    val envelope = """{"jsonrpc":"2.0","id":$id,"result":$result}"""
                    BinaryFrameCodec().encode(BinaryFrame(0u, 0u, envelope.encodeToByteArray()))
                } else {
                    reply(paramsId, request, result)
                }
            }
        HerdrSession.connect(transport, framed = framed).useSession { block(it) }
    }
}

private fun invalidObjects(
    baseline: JsonObject,
    overrides: List<JsonElement>,
): List<JsonElement> =
    baseline.keys.map { JsonObject(baseline - it) } +
        overrides.map { if (it is JsonObject) JsonObject(baseline + it) else it }

private suspend inline fun HerdrSession.useSession(block: (HerdrSession) -> Unit) {
    try {
        block(this)
    } finally {
        close()
    }
}

private fun json(value: String): JsonElement = Json.parseToJsonElement(value)
