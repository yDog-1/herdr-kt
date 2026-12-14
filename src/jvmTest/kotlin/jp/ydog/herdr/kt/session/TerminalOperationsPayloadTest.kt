package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.rpc.generated.AttachResult
import jp.ydog.herdr.kt.rpc.generated.Children
import jp.ydog.herdr.kt.rpc.generated.Display
import jp.ydog.herdr.kt.rpc.generated.Empty
import jp.ydog.herdr.kt.rpc.generated.FirstMessage
import jp.ydog.herdr.kt.rpc.generated.Foreground
import jp.ydog.herdr.kt.rpc.generated.IdleOrWorking
import jp.ydog.herdr.kt.rpc.generated.InitialSize
import jp.ydog.herdr.kt.rpc.generated.InterruptResult
import jp.ydog.herdr.kt.rpc.generated.KeysResult
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.PutBeginResult
import jp.ydog.herdr.kt.rpc.generated.PutPieceResult
import jp.ydog.herdr.kt.rpc.generated.PutResult
import jp.ydog.herdr.kt.rpc.generated.ReadResult
import jp.ydog.herdr.kt.rpc.generated.RemoveResult
import jp.ydog.herdr.kt.rpc.generated.RunResult
import jp.ydog.herdr.kt.rpc.generated.SendResult
import jp.ydog.herdr.kt.rpc.generated.Status
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalInterruptRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeepRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeysRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutAbortRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutBeginRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutChunkRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutFinishRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.rpc.generated.WaitResult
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TerminalOperationsPayloadTest {
    private val fixtureSource = requireNotNull(javaClass.getResource("/contracts/terminal-rpc.json"))
    private val fixtures = json(fixtureSource.readText()).jsonObject
    private val nil = OptionalNullable.Null
    private val caller = arg("t1")
    private val handle = "0123456789abcdef"
    private val longHandle = "f".repeat(64)
    private val text = "café\nnext"
    private val max = ULong.MAX_VALUE
    private val minimal = Terminal("t7", emptyMap(), emptyList(), "/", "live", 0u, "exact", 0u, 0u)
    private val nullTerminal =
        minimal.copy(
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
    private val fullTerminal =
        Terminal(
            address = "peer/t7",
            labels = mapOf("job" to "café"),
            argv = listOf("sh", "-c", "exit 7"),
            cwd = "/work",
            state = "finished",
            createdMs = max,
            screen = "inexact",
            cols = UShort.MAX_VALUE,
            rows = 1u,
            dieWithParent = set(true),
            exitCode = arg(Int.MIN_VALUE),
            finishedMs = arg(max - 1u),
            firstMessage = arg(FirstMessage(false, nil, arg(false), arg(max))),
            foreground = arg(Foreground(Int.MAX_VALUE, "sh", listOf("sh"), "/work")),
            identity = set("fixture"),
            keep = set(true),
            name = arg("worker"),
            notify = set(true),
            parent = caller,
            pasteGapMs = arg(1u),
            pid = arg(UInt.MAX_VALUE),
            reason = arg("future_reason"),
            records = set(mapOf("build" to Status("working", progress = arg(255u)))),
            reported = set(true),
            rm = set(true),
            signal = arg(9),
            status = arg(Status("blocked", set("probe"), arg("permission"), set("Continue?"), arg(0u), set("Review"))),
            statusMs = arg(99u),
            stop = arg("esc"),
            submit = arg("enter"),
            template = arg("probe"),
            title = set("shell"),
            turn = set(6u),
            additionalProperties = extension("""{"enabled":false}"""),
        )
    private val timeout = WaitResult("t7", false, "timeout", 0u, emptyList())
    private val childExit =
        WaitResult("t8", true, "exit", max, emptyList(), arg(Int.MAX_VALUE), nil, arg(Int.MIN_VALUE), nil)
    private val children =
        WaitResult(
            "t7",
            true,
            "children",
            max,
            listOf(childExit),
            from = caller,
            status = arg("future_status"),
            additionalProperties = extension("[null,1]"),
        )
    private val display =
        Display(
            bg = arg("#010203"),
            cell = arg(listOf(0u, UInt.MAX_VALUE)),
            cursor = arg("#112233"),
            fg = arg("#abcdef"),
            additionalProperties = extension("""["ok"]"""),
        )
    private val put = PutResult("/state/image.bin", 3u)
    private val emptyFile = PutResult("/state/file", 0u)

    // Numeric boundary witnesses exercise serialization, not Core upload limits.
    private val maxPut = PutResult("/state/file-2.bin", max, extension("[null]"))

    @Test
    fun labelPayload() =
        contract("label", { TerminalLabelRpc.label(it, emptyMap(), "t7") }) {
            verify("omitted", minimal) { TerminalLabelRpc.label(it, emptyMap(), "t7") }
            verify("updated", fullTerminal) { TerminalLabelRpc.label(it, mapOf("job" to "café", "drop" to ""), "t7") }
            verify("cleared", nullTerminal) { TerminalLabelRpc.label(it, mapOf("job" to ""), "t7") }
        }

    @Test
    fun killPayload() =
        contract("kill", { TerminalKillRpc.kill(it, "t7") }) {
            verify("omitted", minimal) { TerminalKillRpc.kill(it, "t7") }
            verify("nulls", nullTerminal) { TerminalKillRpc.kill(it, "t7", nil) }
            verify("caller", fullTerminal) { TerminalKillRpc.kill(it, "peer/t7", caller) }
        }

    @Test
    fun rmPayload() =
        contract("rm", { TerminalRmRpc.rm(it, "t7") }) {
            verify("omitted", RemoveResult("t7")) { TerminalRmRpc.rm(it, "t7") }
            verify("nulls", RemoveResult("t7", extension("null"))) { TerminalRmRpc.rm(it, "t7", nil) }
            verify("caller", RemoveResult("peer/t7")) { TerminalRmRpc.rm(it, "peer/t7", caller) }
        }

    @Test
    fun interruptPayload() =
        contract("interrupt", { TerminalInterruptRpc.interrupt(it, "t7") }) {
            verify("omitted", InterruptResult("unknown", "ctrl+c")) { TerminalInterruptRpc.interrupt(it, "t7") }
            verify("nulls", InterruptResult("stopped", "esc")) { TerminalInterruptRpc.interrupt(it, "t7", nil) }
            verify("zero", InterruptResult("still_working", "esc")) {
                TerminalInterruptRpc.interrupt(it, "t7", arg(0.0))
            }
            verify("fraction", InterruptResult("future_outcome", "esc", extension("true"))) {
                TerminalInterruptRpc.interrupt(it, "t7", arg(0.25))
            }
        }

    @Test
    fun keepPayload() =
        contract("keep", { TerminalKeepRpc.keep(it, false, "t7") }) {
            verify("omitted", minimal) { TerminalKeepRpc.keep(it, false, "t7") }
            verify("enabled", fullTerminal) { TerminalKeepRpc.keep(it, true, "t7") }
            verify("disabled", nullTerminal) { TerminalKeepRpc.keep(it, false, "t7") }
        }

    @Test
    fun keysPayload() =
        contract("keys", { TerminalKeysRpc.keys(it, emptyList(), "t7") }) {
            verify("omitted", KeysResult(0u)) { TerminalKeysRpc.keys(it, emptyList(), "t7") }
            verify("nulls", KeysResult(2u, nil)) { TerminalKeysRpc.keys(it, listOf("enter"), "t7", nil) }
            verify("caller", KeysResult(max, arg("future_status"))) {
                TerminalKeysRpc.keys(it, listOf("up", "ctrl+c", "é"), "peer/t7", caller)
            }
        }

    @Test
    fun readPayload() =
        contract("read", { TerminalReadRpc.read(it, "t7") }) {
            verify("omitted", ReadResult("", true, "screen")) { TerminalReadRpc.read(it, "t7") }
            verify("defaults", ReadResult("line", true, "screen", nil)) { TerminalReadRpc.read(it, "t7", nil, set(0u)) }
            verify("history", ReadResult("café\nline", false, "history")) {
                TerminalReadRpc.read(it, "peer/t7", caller, set(12u))
            }
            verify("max", ReadResult("alternate", false, "stitched", arg("blocked"), extension("[0]"))) {
                TerminalReadRpc.read(it, "t7", lines = set(max))
            }
        }

    @Test
    fun sendPayload() =
        contract("send", { TerminalSendRpc.send(it, "t7", text) }) {
            verify("omitted", SendResult(0u)) { TerminalSendRpc.send(it, "t7", text) }
            verify("nulls", SendResult(0u, nil, nil, nil)) {
                TerminalSendRpc.send(it, "t7", text, caller = nil, `if` = nil, timeout = nil)
            }
            verify("defaults", SendResult(1u, arg(false), arg("idle"))) {
                TerminalSendRpc.send(it, "t7", text, force = set(false), wait = set(false))
            }
            verify("idle", SendResult(2u, arg(false), arg("idle"), arg(timeout))) {
                TerminalSendRpc.send(
                    it,
                    "t7",
                    text,
                    `if` = arg(IdleOrWorking.Idle),
                    timeout = arg(0.0),
                    wait = set(true),
                )
            }
            verify("working", SendResult(max, arg(true), arg("working"), arg(children))) {
                TerminalSendRpc.send(
                    it,
                    "peer/t7",
                    "",
                    caller,
                    set(true),
                    arg(IdleOrWorking.Working),
                    arg(0.5),
                    set(true),
                )
            }
        }

    @Test
    fun waitPayload() =
        contract("wait", { TerminalWaitRpc.wait(it) }) {
            verify("omitted", timeout) { TerminalWaitRpc.wait(it) }
            verify("nulls", timeout.copy(exitCode = nil, from = nil, signal = nil, status = nil)) {
                TerminalWaitRpc.wait(it, nil, nil, nil, nil, nil)
            }
            verify("output", timeout.copy(ended = true, reason = "output")) {
                TerminalWaitRpc.wait(it, output = arg("match"), terminal = arg("t7"), timeout = arg(0.25))
            }
            verify("any", children) {
                TerminalWaitRpc.wait(it, caller = caller, children = arg(Children.Any), timeout = arg(0.0))
            }
            verify("all", children) { TerminalWaitRpc.wait(it, children = arg(Children.All), terminal = arg("t7")) }
        }

    @Test
    fun runPayload() =
        contract("run", { TerminalRunRpc.run(it) }) {
            verify("omitted", runResult(minimal)) { TerminalRunRpc.run(it) }
            verify("defaults", runResult(minimal.copy(keep = set(false), identity = set(""), turn = set(0u)))) {
                TerminalRunRpc.run(
                    it,
                    argv = set(emptyList()),
                    dieWithParent = set(false),
                    env = set(emptyMap()),
                    keep = set(false),
                    labels = set(emptyMap()),
                    noNotify = set(false),
                    noParent = set(false),
                    outliveParent = set(false),
                    rm = set(false),
                    wait = set(false),
                )
            }
            verify("nulls", runResult(nullTerminal, wait = nil, output = nil)) {
                TerminalRunRpc
                    .run(
                        it,
                        caller = nil,
                        cwd = nil,
                        display = nil,
                        line = nil,
                        name = nil,
                        on = nil,
                        parent = nil,
                        size = nil,
                        timeout = nil,
                    )
            }
            verify("line", runResult(minimal, output = arg("ok"))) {
                TerminalRunRpc.run(
                    it,
                    line = arg("printf ok"),
                    rm = set(true),
                    size = arg(InitialSize(UShort.MAX_VALUE, 1u)),
                    timeout = arg(0.0),
                )
            }
            verify("full", runResult(fullTerminal, arg(children), arg("café")), ::runWithAllOptions)
        }

    private suspend fun runWithAllOptions(session: HerdrSession): RunResult =
        TerminalRunRpc.run(
            session,
            argv = set(listOf("sh", "-c", "exit 7")),
            caller = caller,
            cwd = arg("/work"),
            dieWithParent = set(true),
            display = arg(display),
            env = set(mapOf("TERM" to "xterm")),
            keep = set(true),
            labels = set(mapOf("job" to "café")),
            name = arg("worker"),
            noNotify = set(false),
            noParent = set(true),
            on = arg("peer"),
            outliveParent = set(false),
            parent = arg("t2"),
            rm = set(false),
            size = arg(InitialSize(1u, UShort.MAX_VALUE, extension("true"))),
            timeout = arg(1.25),
            wait = set(true),
        )

    @Test
    fun attachPayload() =
        contract("attach", { TerminalAttachRpc.attach(it, 0u, 0u, "t7") }) {
            verify("omitted", AttachResult(1u, minimal, false, false)) { TerminalAttachRpc.attach(it, 0u, 0u, "t7") }
            verify("defaults", AttachResult(1u, nullTerminal, false, false)) {
                val defaultDisplay = Display(nil, nil, nil, nil)
                TerminalAttachRpc.attach(
                    it,
                    0u,
                    0u,
                    "t7",
                    nil,
                    set(defaultDisplay),
                    set(0u),
                    set(false),
                    set(false),
                    set(false),
                )
            }
            verify("observer", AttachResult(UInt.MAX_VALUE, fullTerminal, false, true, extension("\"yes\""))) {
                TerminalAttachRpc
                    .attach(
                        it,
                        UShort.MAX_VALUE,
                        1u,
                        "peer/t7",
                        caller,
                        set(display),
                        set(max),
                        set(true),
                        set(true),
                        set(true),
                    )
            }
        }

    @Test
    fun putPayload() =
        contract("put", { TerminalPutRpc.put(it, "AAH/", "image.bin", "t7") }) {
            verify("omitted", put) { TerminalPutRpc.put(it, "AAH/", "image.bin", "t7") }
            verify("empty", emptyFile) { TerminalPutRpc.put(it, "", "", "t7") }
            verify("remote", maxPut) { TerminalPutRpc.put(it, "YQ==", "../café.bin", "peer/t7") }
        }

    @Test
    fun putBeginPayload() =
        contract("put_begin", { TerminalPutBeginRpc.putBegin(it, 3u, "image.bin", "t7", handle) }) {
            verify("omitted", PutBeginResult(handle)) {
                TerminalPutBeginRpc.putBegin(it, 3u, "image.bin", "t7", handle)
            }
            verify("zero", PutBeginResult(handle, extension("true"))) {
                TerminalPutBeginRpc.putBegin(it, 0u, "", "t7", handle)
            }
            verify("max", PutBeginResult(longHandle)) {
                TerminalPutBeginRpc.putBegin(it, max, "image.bin", "t7", longHandle)
            }
        }

    @Test
    fun putChunkPayload() =
        contract("put_chunk", { TerminalPutChunkRpc.putChunk(it, "AAH/", 4u, handle) }) {
            verify("omitted", PutPieceResult(7u)) { TerminalPutChunkRpc.putChunk(it, "AAH/", 4u, handle) }
            verify("zero", PutPieceResult(0u, extension("true"))) { TerminalPutChunkRpc.putChunk(it, "", 0u, handle) }
            verify("max", PutPieceResult(max)) { TerminalPutChunkRpc.putChunk(it, "", max, longHandle) }
        }

    @Test
    fun putAbortPayload() =
        contract("put_abort", { TerminalPutAbortRpc.putAbort(it, handle) }) {
            verify("omitted", Empty()) { TerminalPutAbortRpc.putAbort(it, handle) }
            verify("extension", Empty(extension("""{"ok":true}"""))) { TerminalPutAbortRpc.putAbort(it, longHandle) }
        }

    @Test
    fun putFinishPayload() =
        contract("put_finish", { TerminalPutFinishRpc.putFinish(it, handle) }) {
            verify("omitted", put) { TerminalPutFinishRpc.putFinish(it, handle) }
            verify("zero", emptyFile) { TerminalPutFinishRpc.putFinish(it, longHandle) }
            verify("max", maxPut) { TerminalPutFinishRpc.putFinish(it, handle) }
        }

    private fun <T> contract(
        operation: String,
        minimalCall: suspend (HerdrSession) -> T,
        check: suspend TerminalPayload<T>.() -> Unit,
    ) = runBlocking {
        val method = "terminal.$operation"
        val payload = TerminalPayload<T>(method, fixtures.getValue(method).jsonObject)
        payload.check()
        payload.rejectMalformedResults(minimalCall)
    }
}

private class TerminalPayload<T>(
    private val method: String,
    private val fixture: JsonObject,
) {
    private val framed =
        method in
            setOf(
                "terminal.attach",
                "terminal.put_begin",
                "terminal.put_chunk",
                "terminal.put_abort",
                "terminal.put_finish",
            )
    private val valid = fixture.getValue("valid").jsonObject
    private val visited = mutableSetOf<String>()

    suspend fun verify(
        id: String,
        expected: T,
        call: suspend (HerdrSession) -> T,
    ) {
        assertTrue(visited.add(id), "duplicate $method/$id")
        val case = valid.getValue(id).jsonObject
        reply(case.getValue("params"), case.getValue("result")) { session ->
            assertEquals(expected, call(session), "$method/$id")
        }
    }

    suspend fun rejectMalformedResults(call: suspend (HerdrSession) -> T) {
        assertEquals(valid.keys, visited, "$method positive cases")
        val baseline = valid.getValue("omitted").jsonObject
        val result = baseline.getValue("result").jsonObject
        val missing = result.keys.map { JsonObject(result - it) }
        val invalid =
            fixture.getValue("invalidResults").jsonArray.map { override ->
                if (override is JsonObject) JsonObject(result + override) else override
            }
        for (bad in missing + invalid) {
            reply(baseline.getValue("params"), bad) { session ->
                val channel = (bad as? JsonObject)?.get("channel") as? JsonPrimitive
                val malformedChannel = channel == null || channel.isString || channel.content.toUIntOrNull() == null
                if (method == "terminal.attach" && malformedChannel) {
                    val failure = assertFailsWith<RpcOutcomeUnknownException>("$method accepted $bad") { call(session) }
                    assertEquals(method, failure.method)
                } else {
                    assertFailsWith<IllegalArgumentException>("$method accepted $bad") { call(session) }
                }
            }
        }
    }

    private suspend fun reply(
        params: JsonElement,
        result: JsonElement,
        call: suspend (HerdrSession) -> Unit,
    ) {
        val transport =
            ScriptedTransport { request, bytes ->
                val id = request.getValue("id").jsonPrimitive.long
                if (request.getValue("method") == JsonPrimitive("hello")) {
                    assertNull(bytes)
                    assertEquals(JsonPrimitive(framed), request.getValue("params").jsonObject["framed"])
                    plainResult(id, helloResult(framed = framed))
                } else {
                    assertEquals(json("""{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}"""), request)
                    if (framed) {
                        val frame = BinaryFrameCodec().feed(assertNotNull(bytes)).single()
                        assertEquals(0u, frame.channel)
                        assertEquals(0u.toUByte(), frame.kind)
                        assertEquals(request, json(frame.payload.decodeToString()))
                        val response = """{"jsonrpc":"2.0","id":$id,"result":$result}"""
                        BinaryFrameCodec().encode(BinaryFrame(0u, 0u, response.encodeToByteArray()))
                    } else {
                        assertNull(bytes)
                        plainResult(id, result.toString())
                    }
                }
            }
        val session = HerdrSession.connect(transport, framed = framed)
        try {
            call(session)
        } finally {
            session.close()
        }
    }
}

private fun runResult(
    terminal: Terminal,
    wait: OptionalNullable<WaitResult> = OptionalNullable.Omitted,
    output: OptionalNullable<String> = OptionalNullable.Omitted,
): RunResult =
    RunResult(
        address = terminal.address,
        labels = terminal.labels,
        argv = terminal.argv,
        cwd = terminal.cwd,
        state = terminal.state,
        createdMs = terminal.createdMs,
        screen = terminal.screen,
        cols = terminal.cols,
        rows = terminal.rows,
        dieWithParent = terminal.dieWithParent,
        exitCode = terminal.exitCode,
        finishedMs = terminal.finishedMs,
        firstMessage = terminal.firstMessage,
        foreground = terminal.foreground,
        identity = terminal.identity,
        keep = terminal.keep,
        name = terminal.name,
        notify = terminal.notify,
        output = output,
        parent = terminal.parent,
        pasteGapMs = terminal.pasteGapMs,
        pid = terminal.pid,
        reason = terminal.reason,
        records = terminal.records,
        reported = terminal.reported,
        rm = terminal.rm,
        signal = terminal.signal,
        status = terminal.status,
        statusMs = terminal.statusMs,
        stop = terminal.stop,
        submit = terminal.submit,
        template = terminal.template,
        title = terminal.title,
        turn = terminal.turn,
        wait = wait,
        additionalProperties = terminal.additionalProperties,
    )

private fun <T> arg(value: T) = OptionalNullable.Value(value)

private fun <T> set(value: T) = Optional.Value(value)

private fun json(value: String): JsonElement = Json.parseToJsonElement(value)

private fun extension(value: String) = mapOf("extension" to json(value))
