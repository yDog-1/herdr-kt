package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.rpc.generated.FirstMessage
import jp.ydog.herdr.kt.rpc.generated.Foreground
import jp.ydog.herdr.kt.rpc.generated.ListResult
import jp.ydog.herdr.kt.rpc.generated.MachineView
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.Status
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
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

class TerminalQueryPayloadContractTest {
    private val fixtures =
        Json
            .parseToJsonElement(requireNotNull(javaClass.getResource("/contracts/terminal-query.json")).readText())
            .jsonObject

    private val minimalTerminal =
        Terminal(
            "t7",
            emptyMap(),
            emptyList(),
            "/",
            "live",
            0uL,
            "exact",
            0u,
            0u,
            dieWithParent = Optional.Omitted,
            identity = Optional.Omitted,
            keep = Optional.Omitted,
            notify = Optional.Omitted,
            parent = OptionalNullable.Omitted,
            reported = Optional.Omitted,
            rm = Optional.Omitted,
            status = OptionalNullable.Omitted,
            statusMs = OptionalNullable.Omitted,
            template = OptionalNullable.Omitted,
            title = Optional.Omitted,
            turn = Optional.Omitted,
        )
    private val emptyListResult = ListResult(emptyList(), 0uL, emptyList())

    @Test
    fun getPreservesCallerAndTerminalFields() =
        runBlocking {
            withReply("terminal.get", "omitted", result("terminal.get", "minimal")) { session ->
                assertEquals(minimalTerminal, TerminalGetRpc.get(session, "t7"))
            }
            withReply("terminal.get", "explicitNull", result("terminal.get", "nulls")) { session ->
                val expected =
                    minimalTerminal.copy(
                        exitCode = OptionalNullable.Null,
                        finishedMs = OptionalNullable.Null,
                        firstMessage = OptionalNullable.Null,
                        foreground = OptionalNullable.Null,
                        name = OptionalNullable.Null,
                        parent = OptionalNullable.Null,
                        pasteGapMs = OptionalNullable.Null,
                        pid = OptionalNullable.Null,
                        reason = OptionalNullable.Null,
                        signal = OptionalNullable.Null,
                        status = OptionalNullable.Null,
                        statusMs = OptionalNullable.Null,
                        stop = OptionalNullable.Null,
                        submit = OptionalNullable.Null,
                        template = OptionalNullable.Null,
                    )
                assertEquals(expected, TerminalGetRpc.get(session, "worker", OptionalNullable.Null))
            }
            withReply("terminal.get", "caller", result("terminal.get", "full")) { session ->
                assertEquals(fullTerminal(), TerminalGetRpc.get(session, "peer/t7", OptionalNullable.Value("t1")))
            }
        }

    @Test
    fun getRejectsInvalidTerminalResults() =
        runBlocking {
            for ((id, invalid) in invalidResults("terminal.get")) {
                withReply("terminal.get", "omitted", invalid) { session ->
                    assertFailsWith<IllegalArgumentException>(id) { TerminalGetRpc.get(session, "t7") }
                }
            }
        }

    @Test
    fun listPreservesFiltersAndNestedResults() =
        runBlocking {
            val empty = result("terminal.list", "minimal")
            withReply("terminal.list", "omitted", empty) { session ->
                assertEquals(emptyListResult, TerminalListRpc.list(session))
            }
            withReply("terminal.list", "defaults", empty) { session ->
                val list = TerminalListRpc.list(session, Optional.Value(false), Optional.Value(emptyMap()))
                assertEquals(emptyListResult, list)
            }
            withReply("terminal.list", "allOnly", empty) { session ->
                assertEquals(emptyListResult, TerminalListRpc.list(session, all = Optional.Value(true)))
            }
            withReply("terminal.list", "labelsOnly", empty) { session ->
                val list = TerminalListRpc.list(session, labels = Optional.Value(mapOf("job" to "")))
                assertEquals(emptyListResult, list)
            }
            withReply("terminal.list", "filtered", result("terminal.list", "full")) { session ->
                val filters = Optional.Value(mapOf("job" to "café=night", "team" to "ops"))
                assertEquals(fullList(), TerminalListRpc.list(session, Optional.Value(true), filters))
            }
        }

    @Test
    fun listRejectsInvalidListResults() =
        runBlocking {
            for ((id, invalid) in invalidResults("terminal.list")) {
                withReply("terminal.list", "omitted", invalid) { session ->
                    assertFailsWith<IllegalArgumentException>(id) { TerminalListRpc.list(session) }
                }
            }
        }

    private fun fullTerminal() =
        Terminal(
            address = "peer/t7",
            labels = mapOf("job" to "café=night"),
            argv = listOf("sh", "-c", "exit 7"),
            cwd = "/work",
            state = "future_state",
            createdMs = ULong.MAX_VALUE,
            screen = "inexact",
            cols = UShort.MAX_VALUE,
            rows = 65534u,
            dieWithParent = Optional.Value(true),
            exitCode = OptionalNullable.Value(Int.MIN_VALUE),
            finishedMs = OptionalNullable.Value(ULong.MAX_VALUE - 1uL),
            firstMessage =
                OptionalNullable.Value(
                    FirstMessage(
                        sent = false,
                        reason = OptionalNullable.Value("no_submit"),
                        started = OptionalNullable.Null,
                        turn = OptionalNullable.Value(0uL),
                        additionalProperties = mapOf("extension" to JsonPrimitive(8)),
                    ),
                ),
            foreground =
                OptionalNullable.Value(
                    Foreground(
                        Int.MAX_VALUE,
                        "sh",
                        listOf("sh", "-c"),
                        "/work/tmp",
                        additionalProperties = mapOf("extension" to JsonPrimitive(true)),
                    ),
                ),
            identity = Optional.Value("core test"),
            keep = Optional.Value(true),
            name = OptionalNullable.Value("worker"),
            notify = Optional.Value(true),
            parent = OptionalNullable.Value("t1"),
            pasteGapMs = OptionalNullable.Value(3uL),
            pid = OptionalNullable.Value(UInt.MAX_VALUE),
            reason = OptionalNullable.Value("future_reason"),
            records =
                Optional.Value(
                    mapOf(
                        "build" to Status("custom", progress = OptionalNullable.Value(UByte.MAX_VALUE)),
                        "scan" to Status("idle"),
                    ),
                ),
            reported = Optional.Value(true),
            rm = Optional.Value(true),
            signal = OptionalNullable.Value(9),
            status = OptionalNullable.Value(blockedStatus()),
            statusMs = OptionalNullable.Value(55uL),
            stop = OptionalNullable.Value("esc"),
            submit = OptionalNullable.Value("enter"),
            template = OptionalNullable.Value("review"),
            title = Optional.Value("shell"),
            turn = Optional.Value(6uL),
            additionalProperties = mapOf("extension" to JsonObject(mapOf("enabled" to JsonPrimitive(false)))),
        )

    private fun blockedStatus() =
        Status(
            "blocked",
            app = Optional.Value("tool"),
            kind = OptionalNullable.Value("permission"),
            msg = Optional.Value("Continue?"),
            progress = OptionalNullable.Value(0u.toUByte()),
            title = Optional.Value("Review"),
            additionalProperties = mapOf("extension" to JsonNull),
        )

    private fun fullList() =
        ListResult(
            terminals =
                listOf(
                    Terminal(
                        "t3",
                        mapOf("job" to "café=night"),
                        listOf("true"),
                        "/tmp",
                        "finished",
                        12uL,
                        "exact",
                        UShort.MAX_VALUE,
                        24u,
                        exitCode = OptionalNullable.Value(0),
                        reason = OptionalNullable.Value("exited"),
                        foreground = OptionalNullable.Null,
                    ),
                    minimalTerminal.copy(address = "peer/t7"),
                ),
            hiddenFinished = ULong.MAX_VALUE,
            machines =
                listOf(
                    MachineView(
                        "peer",
                        "user@peer",
                        "opaque-id",
                        "build-host",
                        "0.1.23",
                        "unreachable",
                        keepsRunningAfterLogout = OptionalNullable.Value(true),
                        logoutLingerUser = OptionalNullable.Value("user"),
                        session = OptionalNullable.Value("build"),
                        sinceMs = OptionalNullable.Value(ULong.MAX_VALUE),
                        temporary = Optional.Value(true),
                        via = Optional.Value(true),
                        why = OptionalNullable.Value("no route"),
                        additionalProperties = mapOf("extra" to JsonPrimitive(5)),
                    ),
                    olderMachine(),
                    MachineView(
                        "offline",
                        "off",
                        "off-id",
                        "off-host",
                        "0.1.23",
                        "future_state",
                        keepsRunningAfterLogout = OptionalNullable.Null,
                        logoutLingerUser = OptionalNullable.Null,
                        session = OptionalNullable.Null,
                        sinceMs = OptionalNullable.Null,
                        temporary = Optional.Value(false),
                        via = Optional.Value(false),
                        why = OptionalNullable.Null,
                    ),
                ),
            additionalProperties = mapOf("extension" to JsonPrimitive(true)),
        )

    private fun olderMachine() =
        MachineView(
            "older",
            "old",
            "old-id",
            "old-host",
            "0.1.11",
            "connecting",
            keepsRunningAfterLogout = OptionalNullable.Omitted,
            logoutLingerUser = OptionalNullable.Omitted,
            temporary = Optional.Omitted,
            via = Optional.Omitted,
        )

    private fun result(
        method: String,
        id: String,
    ): JsonElement =
        fixtures
            .getValue(method)
            .jsonObject
            .getValue("validResults")
            .jsonObject
            .getValue(id)

    private fun invalidResults(method: String): List<Pair<String, JsonElement>> {
        val cases = fixtures.getValue(method).jsonObject
        val minimal = result(method, "minimal").jsonObject
        return cases.getValue("invalidResults").jsonArray.map { "invalid root $it" to it } +
            cases.getValue("missingResultFields").jsonArray.map {
                val key = it.jsonPrimitive.content
                "missing $key" to JsonObject(minimal - key)
            } +
            cases.getValue("invalidResultFields").jsonArray.map {
                "bad field $it" to JsonObject(minimal + it.jsonObject)
            }
    }

    private suspend fun withReply(
        method: String,
        paramsId: String,
        reply: JsonElement,
        block: suspend (HerdrSession) -> Unit,
    ) {
        val expectedParams =
            fixtures
                .getValue(method)
                .jsonObject
                .getValue("validParams")
                .jsonObject
                .getValue(paramsId)
        val transport =
            ScriptedTransport { request, _ ->
                val id = request.getValue("id").jsonPrimitive.long
                when (val routed = request.getValue("method").jsonPrimitive.content) {
                    "hello" -> {
                        plainResult(id, helloResult())
                    }

                    method -> {
                        assertEquals(JsonPrimitive("2.0"), request.getValue("jsonrpc"))
                        assertEquals(setOf("jsonrpc", "id", "method", "params"), request.keys)
                        assertEquals(expectedParams, request.getValue("params"), "$method/$paramsId")
                        plainResult(id, reply.toString())
                    }

                    else -> {
                        error("Expected $method, got $routed")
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
