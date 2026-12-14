package jp.ydog.herdr.kt.events

import jp.ydog.herdr.kt.rpc.generated.Foreground
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.Status
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.session.SessionException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fixtures follow Core's Events and Documents sections in `schema/README.md` at
 * `d21484342a1431b018f41e753b328ad049983649`.
 */
class EventNotificationDecoderTest {
    private val decoder = EventNotificationDecoder()
    private val terminal =
        Terminal(
            address = "t7",
            labels = mapOf("team" to "red"),
            argv = listOf("sh", "-l"),
            cwd = "/tmp",
            state = "live",
            createdMs = 1uL,
            screen = "main",
            cols = 80u,
            rows = 24u,
        )

    @Test
    fun createdCarriesTheWholeTerminal() {
        assertEquals(terminal, decodeEvent<CreatedEvent>("created", TERMINAL).record)
    }

    @Test
    fun restartedCarriesTheReplacementTerminal() {
        assertEquals(terminal, decodeEvent<RestartedEvent>("restarted", TERMINAL).record)
    }

    @Test
    fun lostCarriesTheEndFactsWithNoFinishTimestamp() {
        val lost =
            decodeEvent<LostEvent>(
                "lost",
                """{"reason":"signaled","exit_code":null,"signal":15,"finished_ms":null}""",
            )
        assertEquals("signaled", lost.reason)
        assertNull(lost.exitCode)
        assertEquals(15, lost.signal)
        assertNull(lost.finishedMs)
    }

    @Test
    fun finishedCarriesTheEndFactsAndTimestamp() {
        val finished =
            decodeEvent<FinishedEvent>(
                "finished",
                """{"reason":"exited","exit_code":137,"signal":null,"finished_ms":17}""",
            )
        assertEquals("exited", finished.reason)
        assertEquals(137, finished.exitCode)
        assertNull(finished.signal)
        assertEquals(17uL, finished.finishedMs)
    }

    @Test
    fun removedCarriesTheAddressAndAnEmptyDataObject() {
        val removed = decodeEvent<RemovedEvent>("removed", "{}")
        assertEquals("t7", removed.terminal)
        assertEquals(JsonObject(emptyMap()), removed.params["data"])
    }

    @Test
    fun keepCarriesTheNewFlag() {
        assertTrue(decodeEvent<KeepEvent>("keep", """{"keep":true}""").keep)
        assertFalse(decodeEvent<KeepEvent>("keep", """{"keep":false}""").keep)
    }

    @Test
    fun statusCarriesTheRootStatusAndEveryRecord() {
        val status =
            decodeEvent<StatusEvent>(
                "status",
                """{"status":{"state":"working","app":"pi"},"records":{"job":{"state":"blocked"}},""" +
                    """"reported":true,"status_ms":99}""",
            )
        assertEquals(Status(state = "working", app = Optional.Value("pi")), status.status)
        assertEquals(mapOf("job" to Status(state = "blocked")), status.records)
        assertTrue(status.reported)
        assertEquals(99uL, status.statusMs)
    }

    @Test
    fun statusKeepsAnExplicitClearDistinctFromAnOmittedTimestamp() {
        val clear =
            decodeEvent<StatusEvent>(
                "status",
                """{"status":null,"records":{},"reported":false,"status_ms":null}""",
            )
        assertNull(clear.status)
        assertNull(clear.statusMs)
        assertEquals(JsonNull, clear.dataObject()["status_ms"])

        val older = decodeEvent<StatusEvent>("status", """{"status":null,"records":{},"reported":false}""")
        assertNull(older.statusMs)
        assertFalse("status_ms" in older.dataObject())
    }

    @Test
    fun turnCarriesTheCounterAndNullableEndingWord() {
        val turn = decodeEvent<TurnEvent>("turn", """{"turn":4,"state":"done"}""")
        assertEquals(4uL, turn.turn)
        assertEquals("done", turn.state)
        assertNull(decodeEvent<TurnEvent>("turn", """{"turn":5,"state":null}""").state)
    }

    @Test
    fun titleCarriesTheNewTitle() {
        assertEquals("build", decodeEvent<TitleEvent>("title", """{"title":"build"}""").title)
    }

    @Test
    fun labelsCarryTheLabelsAndTheWholeRecordWhenItNewlyMatches() {
        val plain = decodeEvent<LabelsEvent>("labels", """{"labels":{"team":"red"}}""")
        assertEquals(mapOf("team" to "red"), plain.labels)
        assertNull(plain.record)
        val added =
            decodeEvent<LabelsEvent>(
                "labels",
                """{"labels":{"team":"red"},"record":$TERMINAL}""",
            )
        assertEquals(mapOf("team" to "red"), added.labels)
        assertEquals(terminal, added.record)
    }

    @Test
    fun sizeCarriesBothDimensions() {
        val size = decodeEvent<SizeEvent>("size", """{"cols":120,"rows":40}""")
        assertEquals(120.toUShort(), size.cols)
        assertEquals(40.toUShort(), size.rows)
    }

    @Test
    fun foregroundCarriesTheWholeProcessOrAnExplicitNull() {
        val running =
            decodeEvent<ForegroundEvent>(
                "foreground",
                """{"pid":7,"name":"sh","argv":["sh"],"cwd":"/tmp"}""",
            )
        assertEquals(Foreground(pid = 7, name = "sh", argv = listOf("sh"), cwd = "/tmp"), running.foreground)
        assertNull(decodeEvent<ForegroundEvent>("foreground", "null").foreground)
    }

    @Test
    fun documentCarriesItsNameVersionAndOptionalMachine() {
        val data = """{"name":"herdr-app","version":3}"""
        val local = decodeEvent<DocEvent>("doc", data)
        assertNull(local.machine)
        assertEquals("herdr-app", local.name)
        assertEquals(3uL, local.version)

        val params = paramsOf("""{"seq":12,"type":"doc","machine":"rohan","data":$data}""")
        val remote = assertIs<DocEvent>(decoder.decode(envelope("event", params)))
        assertEquals("rohan", remote.machine)
        assertEquals("herdr-app", remote.name)
        assertEquals(3uL, remote.version)
        assertEquals(12uL, remote.seq)
        assertEquals(params, remote.params)
    }

    @Test
    fun aTerminalOnAnAddedMachineIsNamedByItsAddress() {
        val params = """{"seq":4,"type":"removed","terminal":"rohan/t7","data":{}}"""
        val removed = assertIs<RemovedEvent>(decoder.decode(envelope("event", json(params))))
        assertEquals("rohan/t7", removed.terminal)
        assertEquals(paramsOf(params), removed.params, "the decoder adds no machine field of its own")
    }

    @Test
    fun unknownEventTypeKeepsItsWholeDataAndParams() {
        val params =
            paramsOf("""{"seq":21,"type":"brand_new","terminal":"rohan/t7","machine":"rohan","data":{"x":[1,2]}}""")
        val notification = assertIs<UnknownEvent>(decoder.decode(envelope("event", params)))
        assertEquals("brand_new", notification.type)
        assertEquals(21uL, notification.seq)
        assertEquals("rohan/t7", notification.terminal)
        assertEquals("rohan", notification.machine)
        assertEquals(json("""{"x":[1,2]}"""), notification.data)
        assertEquals(params, notification.params)
    }

    @Test
    fun unknownMethodKeepsObjectParamsAndAnUnsignedSequenceWhenPresent() {
        val params = paramsOf("""{"seq":5,"detail":"later"}""")
        val notification = assertIs<UnknownNotification>(decoder.decode(envelope("notice", params)))
        assertEquals("notice", notification.method)
        assertEquals(5uL, notification.seq)
        assertEquals(params, notification.params)
    }

    @Test
    fun unknownMethodKeepsAnArrayOfParams() {
        val params = json("""[null,{"detail":"later"},7]""")
        val notification = assertIs<UnknownNotification>(decoder.decode(envelope("notice", params)))
        assertEquals("notice", notification.method)
        assertNull(notification.seq)
        assertEquals(params, notification.params)
    }

    @Test
    fun unknownMethodKeepsOmittedParams() {
        val notification = assertIs<UnknownNotification>(decoder.decode(envelope("notice")))
        assertEquals("notice", notification.method)
        assertNull(notification.seq)
        assertNull(notification.params)
    }

    @Test
    fun unknownMethodDoesNotInterpretAnOpaqueSeqField() {
        val opaque = listOf("null", "-1", "1.5", "18446744073709551616", "\"9\"", """{"cursor":"later"}""")
        for (seq in opaque) {
            val params = paramsOf("""{"seq":$seq,"detail":"later"}""")
            val notification = assertIs<UnknownNotification>(decoder.decode(envelope("notice", params)))
            assertNull(notification.seq, seq)
            assertEquals(params, notification.params)
        }
    }

    @Test
    fun heartbeatAndMissedCarryTheirSequenceAndSnapshot() {
        val heartbeat = assertIs<HeartbeatNotification>(decoder.decode(envelope("heartbeat", json("""{"seq":8}"""))))
        assertEquals(8uL, heartbeat.seq)
        val missed =
            assertIs<MissedNotification>(
                decoder.decode(envelope("missed", json("""{"seq":30,"terminals":[$TERMINAL]}"""))),
            )
        assertEquals(30uL, missed.seq)
        assertEquals(EventSnapshot(30uL, listOf(terminal)), missed.snapshot)
    }

    @Test
    fun rejectsQuotedBooleansInKnownEvents() {
        rejectsEvent("keep", """{"keep":"false"}""")
        rejectsEvent("status", """{"status":null,"records":{},"reported":"true"}""")
    }

    @Test
    fun rejectsMissingEndFactsEvenWhenTheyCanBeNull() {
        val ends =
            mapOf(
                "lost" to """{"reason":"signaled","exit_code":null,"signal":15,"finished_ms":null}""",
                "finished" to """{"reason":"exited","exit_code":0,"signal":null,"finished_ms":17}""",
            )
        for ((type, data) in ends) {
            val fields = paramsOf(data)
            for (key in fields.keys) {
                rejectsEvent(type, JsonObject(fields - key).toString())
            }
        }
    }

    @Test
    fun rejectsEndFactsWithTheWrongNullability() {
        rejectsEvent("lost", """{"reason":null,"exit_code":null,"signal":15,"finished_ms":null}""")
        rejectsEvent("lost", """{"reason":"signaled","exit_code":null,"signal":15,"finished_ms":17}""")
        rejectsEvent("finished", """{"reason":"exited","exit_code":0,"signal":null,"finished_ms":null}""")
    }

    @Test
    fun rejectsMissingStatusAndTurnFieldsEvenWhenTheyCanBeNull() {
        rejectsEvent("status", """{"records":{},"reported":true,"status_ms":null}""")
        rejectsEvent("turn", """{"turn":4}""")
    }

    @Test
    fun rejectsMissingOrMalformedForegroundData() {
        rejectsEvent("foreground", null)
        rejectsEvent("foreground", "[]")
    }

    @Test
    fun rejectsMissingOrMalformedRemovedData() {
        rejectsEvent("removed", null)
        rejectsEvent("removed", "null")
        rejectsEvent("removed", "[]")
    }

    @Test
    fun rejectsNullRecordWhenLabelsDataIncludesOne() {
        rejectsEvent("labels", """{"labels":{},"record":null}""")
    }

    @Test
    fun rejectsNonNotificationEnvelopes() {
        val notice = envelope("notice", paramsOf("{}"))
        val responseFields =
            listOf(
                """{"jsonrpc":"1.0"}""",
                """{"id":null}""",
                """{"result":null}""",
                """{"error":{}}""",
            )
        for (fields in responseFields) {
            assertFailsWith<SessionException>(fields) {
                decoder.decode(JsonObject(notice + paramsOf(fields)))
            }
        }
        assertFailsWith<SessionException> { decoder.decode(JsonObject(notice - "jsonrpc")) }
        assertFailsWith<SessionException> { decoder.decode(JsonObject(notice - "method")) }
    }

    @Test
    fun rejectsMalformedNotificationParams() {
        for (method in listOf("event", "heartbeat", "missed")) {
            assertFailsWith<SessionException>(method) { decoder.decode(envelope(method)) }
            assertFailsWith<SessionException>(method) { decoder.decode(envelope(method, json("[]"))) }
        }
        assertFailsWith<SessionException> { decoder.decode(envelope("notice", json("null"))) }
        assertFailsWith<SessionException> { decoder.decode(envelope("notice", json("42"))) }
        assertFailsWith<SessionException> {
            decoder.decode(envelope("event", paramsOf("""{"type":"removed","seq":"3"}""")))
        }
        assertFailsWith<SessionException> { decoder.decode(envelope("event", paramsOf("""{"seq":3,"data":{}}"""))) }
        rejectsEvent("created", "{}")
    }

    private inline fun <reified T : EventNotification> decodeEvent(
        type: String,
        data: String,
    ): T {
        val envelope = envelope("event", eventParams(type, data))
        val notification = assertIs<T>(decoder.decode(envelope))
        assertEquals(3uL, notification.seq)
        assertEquals(envelope["params"], notification.params)
        if (notification is TerminalEventNotification) assertEquals("t7", notification.terminal)
        return notification
    }

    private fun rejectsEvent(
        type: String,
        data: String?,
    ) {
        val envelope = envelope("event", eventParams(type, data))
        assertFailsWith<SessionException>(envelope.toString()) { decoder.decode(envelope) }
    }

    private fun envelope(
        method: String,
        params: JsonElement? = null,
    ): JsonObject =
        JsonObject(
            buildMap {
                put("jsonrpc", JsonPrimitive("2.0"))
                put("method", JsonPrimitive(method))
                if (params != null) put("params", params)
            },
        )

    private fun eventParams(
        type: String,
        data: String?,
    ): JsonObject =
        JsonObject(
            buildMap {
                put("seq", JsonPrimitive(3))
                put("type", JsonPrimitive(type))
                if (type != "doc") put("terminal", JsonPrimitive("t7"))
                if (data != null) put("data", json(data))
            },
        )

    private fun EventNotification.dataObject(): JsonObject = paramsObject().getValue("data").jsonObject

    private fun EventNotification.paramsObject(): JsonObject = paramsOf(params.toString())

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    private fun paramsOf(text: String): JsonObject = json(text).jsonObject

    private companion object {
        const val TERMINAL =
            """{"address":"t7","labels":{"team":"red"},"argv":["sh","-l"],"cwd":"/tmp","state":"live",""" +
                """"created_ms":1,"screen":"main","cols":80,"rows":24}"""
    }
}
