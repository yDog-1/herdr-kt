package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.RpcDiscoverRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The session half of the pinned wire contract, observed through the isolated fixture.
 *
 * Assertions are taken from the listed class B rows, which need the SDK session to close. These
 * tests verify the pinned Core's wire behavior only; see `docs/inventory/kotlin-b-plan.md` for the
 * uncovered assertions per row.
 */
class PinnedCoreSessionContractTest {
    @Test
    fun plainHelloDiscoveryAndErrors() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(25_000) {
                    val session = HelloRpc.connect(LocalProcessTransport.start(core.transportConfig()))
                    try {
                        val hello = HelloRpc.result(session)
                        assertEquals(1u, hello.generation)
                        assertEquals(32, hello.core.id.length)
                        assertFalse(hello.framed)
                        val methods =
                            RpcDiscoverRpc
                                .discover(session)
                                .jsonObject
                                .getValue("methods")
                                .jsonArray
                        assertEquals(
                            methods.map {
                                it.jsonObject
                                    .getValue("name")
                                    .jsonPrimitive.content
                            },
                            hello.methods,
                        )
                        assertTrue(
                            hello.methods.containsAll(listOf("hello", "server.status", "server.stop", "rpc.discover")),
                        )
                        methods.forEach {
                            val method = it.jsonObject
                            assertTrue(
                                method
                                    .getValue("description")
                                    .jsonPrimitive.content
                                    .isNotEmpty(),
                            )
                            method.getValue("params").jsonArray
                            method
                                .getValue("result")
                                .jsonObject
                                .getValue("schema")
                                .jsonObject
                        }
                        assertPlainProtocolErrors(session)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    private suspend fun assertPlainProtocolErrors(session: HerdrSession) {
        for ((method, params, code, kind) in listOf(
            ErrorCase("no.such", "{}", -32601, "unknown_method"),
            ErrorCase("terminal.list", """{"all":"yes"}""", -32602, "invalid_params"),
        )) {
            val error =
                assertFailsWith<RpcException> {
                    session.call(method, Json.parseToJsonElement(params).jsonObject)
                }
            assertEquals(code, error.code)
            assertEquals(
                kind,
                error.data!!
                    .jsonObject
                    .getValue("kind")
                    .jsonPrimitive.content,
            )
        }
    }

    private data class ErrorCase(
        val method: String,
        val params: String,
        val code: Int,
        val kind: String,
    )

    /** `tests/m0.rs::hello_switches_to_framed_mode`: the reply precedes framed channel-0 DATA. */
    @Test
    fun framedHelloSwitchesChannelZeroToDataFrames() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val session =
                    HelloRpc.connect(
                        LocalProcessTransport.start(core.transportConfig()),
                        framed = Optional.Value(true),
                        generation = OptionalNullable.Value(1u),
                    )
                try {
                    assertTrue(HelloRpc.result(session).framed)
                    assertTrue(ServerStatusRpc.status(session).pid > 0u)
                } finally {
                    session.close()
                }
                val error =
                    assertFailsWith<RpcException> {
                        HelloRpc.connect(
                            LocalProcessTransport.start(core.transportConfig()),
                            generation = OptionalNullable.Value(2u),
                        )
                    }
                assertEquals(
                    "unsupported_generation",
                    error.data!!
                        .jsonObject
                        .getValue("kind")
                        .jsonPrimitive.content,
                )
            }
            val conn = core.connect()

            val hello = conn.callJson(1, "hello", """{"framed":true}""")
            assertEquals(1, hello.intValue("id"))
            assertEquals(true, hello.objectValue("result")!!["framed"]!!.jsonPrimitive.boolean)

            conn.writeFrame(
                PinnedCoreFixture.CONTROL_CHANNEL,
                PinnedCoreFixture.DATA,
                """{"jsonrpc":"2.0","id":2,"method":"server.status"}""".toByteArray(),
            )
            val frame = conn.readFrame()
            assertEquals(PinnedCoreFixture.CONTROL_CHANNEL, frame.channel)
            assertEquals(PinnedCoreFixture.DATA, frame.kind)
            val reply = Json.parseToJsonElement(frame.payload.decodeToString()).jsonObject
            assertEquals(2, reply.intValue("id"))
            assertTrue(reply.objectValue("result")!!.intValue("pid")!! > 0)
        }
    }

    /** `tests/m0.rs::connect_carries_the_protocol_over_stdio`: framed RPC keeps the core identity. */
    @Test
    fun connectKeepsTheProtocolOverStdio() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()

            val hello = conn.callJson(1, "hello", """{"framed":true}""")
            val status = conn.callFramed(2, "server.status")
            assertEquals(
                hello.objectValue("result")!!.objectValue("core"),
                status.objectValue("result")!!.objectValue("core"),
            )

            conn.closeInput()
            assertEquals(0, conn.exitCode())
        }
    }

    @Test
    fun sdkConnectKeepsTheCoreIdentityOverStdio() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(25_000) {
                    val session =
                        HelloRpc.connect(
                            LocalProcessTransport.start(core.transportConfig()),
                            framed = Optional.Value(true),
                        )
                    try {
                        val hello = HelloRpc.result(session)
                        assertTrue(hello.framed)
                        assertEquals(hello.core, ServerStatusRpc.status(session).core)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    /** Plan unit 3: pipelined requests keep their own replies on framed channel 0. */
    @Test
    fun pipelinedRequestIdsKeepTheirOwnReplies() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            conn.callJson(1, "hello", """{"framed":true}""")

            val discoverRequest = """{"jsonrpc":"2.0","id":3,"method":"rpc.discover","params":{}}"""
            val statusRequest = """{"jsonrpc":"2.0","id":4,"method":"server.status","params":{}}"""
            conn.writeFrame(CONTROL, DATA, discoverRequest.toByteArray())
            conn.writeFrame(CONTROL, DATA, statusRequest.toByteArray())

            val replies = mutableMapOf<Int, JsonObject>()
            while (replies.size < 2) {
                val frame = conn.readFrame()
                if (frame.channel == CONTROL && frame.kind == DATA) {
                    val reply = Json.parseToJsonElement(frame.payload.decodeToString()).jsonObject
                    reply.intValue("id")?.let { replies[it] = reply }
                }
            }
            assertEquals(setOf(3, 4), replies.keys)
            assertNotNull(replies.getValue(3).objectValue("result")!!.arrayValue("methods"))
            assertTrue(replies.getValue(4).objectValue("result")!!.intValue("pid")!! > 0)
        }
    }

    /** `tests/m3.rs::events_arrive_in_order_after_a_snapshot`: notification order and sequence. */
    @Test
    fun eventsArriveInOrderAfterTheSnapshot() {
        PinnedCoreFixture.start().use { core ->
            val control = core.connect()
            val subscriber = core.connect()

            val snapshot = subscriber.callJson(1, "events.subscribe")
            assertEquals(0, snapshot.objectValue("result")!!.arrayValue("terminals")!!.size)
            assertTrue("channel" in snapshot.objectValue("result")!!)
            assertEquals("null", snapshot.objectValue("result")!!["channel"]!!.jsonPrimitive.content)
            val snapshotSeq = snapshot.objectValue("result")!!.longValue("seq")!!

            val run = control.callJson(2, "terminal.run", """{"argv":["sh","-c","sleep 60"]}""")
            val address = run.objectValue("result")!!.textValue("address")!!
            control.callJson(3, "terminal.label", """{"terminal":"$address","labels":{"role":"x"}}""")
            val killed = control.callJson(4, "terminal.kill", """{"terminal":"$address"}""")
            assertEquals("finished", killed.objectValue("result")!!.textValue("state"))
            control.callJson(5, "terminal.rm", """{"terminal":"$address"}""")

            val seen = linkedMapOf<String, JsonObject>()
            var previousSeq = snapshotSeq
            while (seen.keys.lastOrNull() != "removed") {
                val notice = nextReportedEvent(subscriber)
                val params = notice.objectValue("params")!!
                assertFalse("id" in notice, "notifications carry no ID: $notice")
                assertEquals(address, params.textValue("terminal"))
                val seq = params.longValue("seq")!!
                assertTrue(seq > previousSeq, "seq must rise: $seq after $previousSeq")
                previousSeq = seq
                seen[params.textValue("type")!!] = params
            }

            assertEquals(listOf("created", "labels", "finished", "removed"), seen.keys.toList())
            val created = seen.getValue("created").objectValue("data")!!
            assertEquals(address, created.textValue("address"))
            assertEquals("live", created.textValue("state"))
            assertEquals("killed", seen.getValue("finished").objectValue("data")!!.textValue("reason"))
        }
    }

    /** `tests/m3.rs::framed_subscribers_get_events_on_their_own_channel`. */
    @Test
    fun framedSubscriberGetsEventsOnItsOwnChannel() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            conn.callJson(1, "hello", """{"framed":true}""")
            val control = core.connect()

            val snapshot = conn.callFramed(2, "events.subscribe").objectValue("result")!!
            val channel = snapshot.intValue("channel")!!
            assertTrue(channel > CONTROL, "events get their own channel: $channel")

            val script = """printf '\033]7501;state=working\033\\'; exec sleep 60"""
            val run = control.callJson(1, "terminal.run", """{"argv":["sh","-c",${jsonQuoted(script)}]}""")
            val address = run.objectValue("result")!!.textValue("address")!!
            awaitRecord(control, 2, address) { (it["status"] as? JsonObject)?.textValue("state") == "working" }
            // Pinned Core queues the status reset and finish together when a reporting terminal ends.
            val killed = control.callJson(3, "terminal.kill", """{"terminal":"$address"}""")
            assertEquals("finished", killed.objectValue("result")!!.textValue("state"))

            val events = readFramedEventsUntilFinished(conn, channel)
            val params = events.map { it.objectValue("params")!! }
            assertTrue(events.none { "id" in it }, "event notifications carry no ID")
            assertTrue(params.all { it.textValue("terminal") == address }, "events name the terminal: $address")
            val lifecycle = params.filter { it.textValue("type") in setOf("created", "finished") }
            assertEquals(listOf("created", "finished"), lifecycle.map { it.textValue("type") })
            val sequences = listOf(snapshot.longValue("seq")!!) + params.map { it.longValue("seq")!! }
            assertTrue(
                sequences.zipWithNext().all { (before, after) -> before < after },
                "event sequence must rise: $sequences",
            )

            val status = conn.callFramed(3, "server.status")
            assertTrue(status.objectValue("result")!!.intValue("pid")!! > 0, "channel 0 still answers")
        }
    }

    /** `tests/m3.rs::filters_pick_terminals_by_address_or_label`: unknown target kind. */
    @Test
    fun unknownTerminalSubscriptionIsNotFound() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val reply = conn.callJson(1, "events.subscribe", """{"terminal":"t99"}""")
            assertEquals(-32000, reply.errorCode())
            assertEquals("not_found", reply.errorKind())
        }
    }

    /** `tests/m3.rs::a_subscriber_that_falls_behind_gets_missed_and_a_snapshot`, heartbeat part. */
    @Test
    fun heartbeatCarriesTheCurrentSequence() {
        PinnedCoreFixture.start(mapOf("HC_HEARTBEAT_MS" to "100")).use { core ->
            val conn = core.connect()
            conn.callJson(1, "events.subscribe")
            val control = core.connect()
            val run = control.callJson(1, "terminal.run", """{"argv":["true"]}""")
            val address = run.objectValue("result")!!.textValue("address")!!

            val lastEventSeq = readUntilFinished(conn, address)
            val started = System.nanoTime()
            while (true) {
                val notice = conn.readJsonLine()
                if (notice.textValue("method") == "heartbeat") {
                    assertTrue(notice.objectValue("params")!!.longValue("seq")!! >= lastEventSeq)
                    val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                    assertTrue(elapsedMs < 2_000, "HC_HEARTBEAT_MS=100 must beat within 2 s, took $elapsedMs ms")
                    return
                }
            }
        }
    }

    /** `tests/m1.rs::finished_terminals_and_ids_survive_server_stop`. */
    @Test
    fun finishedTerminalsAndIdsSurviveServerStop() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val done =
                conn.callJson(1, "terminal.run", """{"argv":["sh","-c","echo bye"]}""").objectValue("result")!!
            assertEquals("t1", done.textValue("address"), "the first terminal in a fresh fixture is t1")
            awaitRecord(conn, 2, "t1") { it.textValue("state") == "finished" }

            val live = conn.callJson(3, "terminal.run", """{"argv":["sleep","60"]}""").objectValue("result")!!
            assertEquals("t2", live.textValue("address"))
            val pid = live.intValue("pid")!!

            core.stopServer()
            awaitGone(pid)

            // A connection starts the next core, which kept both records on disk.
            val after = core.connect()
            val read = after.callJson(1, "terminal.read", """{"terminal":"t1"}""").objectValue("result")!!
            assertEquals("bye", read.textValue("text"), "a finished terminal's output survives the stop: $read")

            val kept = after.callJson(2, "terminal.get", """{"terminal":"t2"}""").objectValue("result")!!
            assertEquals("finished", kept.textValue("state"))
            assertEquals("server_stop", kept.textValue("reason"))
            assertEquals("null", kept["exit_code"]!!.jsonPrimitive.content, "a stopped core reports no exit code")

            val next = after.callJson(3, "terminal.run", """{"argv":["true"]}""").objectValue("result")!!
            assertEquals("t3", next.textValue("address"), "finished terminals keep their ids")
        }
    }

    /** `tests/m0.rs::discoverable_errors_use_their_wire_codes`. */
    @Test
    fun discoverableErrorsUseTheirWireCodes() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val discover = conn.callJson(1, "rpc.discover")
            val methods = discover.objectValue("result")!!.arrayValue("methods")!!

            listOf(
                Triple("terminal.send", "cancelled", -32000),
                Triple("server.restart", "invalid_params", -32602),
                Triple("terminal.put_begin", "internal", -32603),
                Triple("terminal.put_chunk", "internal", -32603),
                Triple("terminal.put_finish", "internal", -32603),
            ).forEach { (name, kind, code) ->
                val method = methods.map { it.jsonObject }.first { it.textValue("name") == name }
                val declared = method.arrayValue("errors")!!.map { it.jsonObject }
                assertTrue(
                    declared.any { it.intValue("code") == code && it.objectValue("data")!!.textValue("kind") == kind },
                    "$name must declare $code/$kind: $declared",
                )
            }
        }
    }

    /** `tests/m0.rs::a_list_without_machines_still_has_them`: required list, empty when none. */
    @Test
    fun terminalListAlwaysCarriesMachines() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val list = conn.callJson(1, "terminal.list").objectValue("result")!!
            assertEquals(0, list.arrayValue("machines")!!.size)
            assertEquals(0, list.arrayValue("terminals")!!.size)
            assertEquals(0, list.intValue("hidden_finished"))
        }
    }

    private fun awaitGone(pid: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (ProcessHandle.of(pid.toLong()).map { it.isAlive }.orElse(false)) {
            check(System.nanoTime() < deadline) { "pid $pid still runs after server stop" }
            Thread.sleep(50)
        }
    }

    private fun readFramedEventsUntilFinished(
        conn: PinnedCoreFixture.Connection,
        channel: Int,
    ): List<JsonObject> {
        val events = mutableListOf<JsonObject>()
        val line = ByteArrayOutputStream()
        while (!hasEvent(events, "finished")) {
            val frame = conn.readFrame()
            if (frame.kind != DATA) continue
            assertEquals(channel, frame.channel, "notifications stay off channel 0")
            for (byte in frame.payload) {
                if (byte == '\n'.code.toByte()) {
                    val text = line.toByteArray().decodeToString(throwOnInvalidSequence = true)
                    line.reset()
                    val notice = Json.parseToJsonElement(text).jsonObject
                    if (notice.textValue("method") == "event") events += notice
                } else {
                    line.write(byte.toInt())
                }
            }
        }
        return events
    }

    private fun hasEvent(
        events: List<JsonObject>,
        type: String,
    ): Boolean = events.any { it.objectValue("params")!!.textValue("type") == type }

    private fun readUntilFinished(
        conn: PinnedCoreFixture.Connection,
        address: String,
    ): Long {
        var lastSeq = -1L
        var type: String? = null
        while (type != "finished") {
            val params = nextReportedEvent(conn).objectValue("params")!!
            if (params.textValue("terminal") == address) {
                lastSeq = params.longValue("seq")!!
                type = params.textValue("type")
            }
        }
        return lastSeq
    }

    /** Reads until one `event` notification that is not a foreground fact arrives. */
    private fun nextReportedEvent(conn: PinnedCoreFixture.Connection): JsonObject {
        var notice: JsonObject
        do {
            notice = conn.readJsonLine()
        } while (!isReportedEvent(notice))
        return notice
    }

    private fun isReportedEvent(notice: JsonObject): Boolean =
        notice.textValue("method") == "event" &&
            notice.objectValue("params")!!.textValue("type") != "foreground"

    private companion object {
        private const val CONTROL = PinnedCoreFixture.CONTROL_CHANNEL
        private const val DATA = PinnedCoreFixture.DATA
    }
}
