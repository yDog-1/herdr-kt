package dev.herdr.sdk.conformance

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PinnedCoreTerminalRpcContractTest {
    /** `tests/m1.rs::runs_a_program_and_keeps_its_result_after_exit`. */
    @Test
    fun finishedRunKeepsItsResult() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val request = listOf("sh", "-c", "echo hello; exit 3")
            val run =
                call(conn, 1, "terminal.run", """{"argv":["sh","-c","echo hello; exit 3"]}""").objectValue("result")!!
            assertEquals("t1", run.textValue("address"), "the first terminal in a fresh fixture is t1")
            assertEquals("live", run.textValue("state"), "a run replies with the live record: $run")
            assertEquals(request, argvOf(run))

            val record = awaitRecord(conn, 2, "t1") { it.textValue("state") == "finished" }
            assertEquals(3, record.intValue("exit_code"))
            assertEquals("exited", record.textValue("reason"))
            assertEquals(request, argvOf(record))
            awaitReadText(conn, 3, "t1", "hello")

            val hidden = call(conn, 4, "terminal.list", "{}").objectValue("result")!!
            assertEquals(0, hidden.arrayValue("terminals")!!.size, "a finished run is hidden: $hidden")
            assertEquals(1, hidden.intValue("hidden_finished"))

            val all = call(conn, 5, "terminal.list", """{"all":true}""").objectValue("result")!!
            val listed = all.arrayValue("terminals")!!.map { it.jsonObject }.first { it.textValue("address") == "t1" }
            assertEquals(3, listed.intValue("exit_code"))
            assertEquals("exited", listed.textValue("reason"))
        }
    }

    /** `tests/m1.rs::kill_hangs_up_then_escalates`. */
    @Test
    fun killHangsUpThenEscalates() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val launched = call(conn, 1, "terminal.run", """{"argv":["sleep","60"]}""")
            val polite = launched.objectValue("result")!!.textValue("address")!!
            val hungUp = call(conn, 2, "terminal.kill", terminalParams(polite)).objectValue("result")!!
            assertEquals("finished", hungUp.textValue("state"))
            assertEquals("killed", hungUp.textValue("reason"))
            assertEquals(1, hungUp.intValue("signal"), "a polite kill hangs up first: $hungUp")

            val stubborn =
                call(
                    conn,
                    3,
                    "terminal.run",
                    """{"argv":["sh","-c","trap '' HUP TERM; echo ready; while :; do sleep 1; done"]}""",
                ).objectValue("result")!!.textValue("address")!!
            awaitReadText(conn, 4, stubborn, "ready")
            val escalated = call(conn, 5, "terminal.kill", terminalParams(stubborn)).objectValue("result")!!
            assertEquals(9, escalated.intValue("signal"), "TERM is ignored, so the kill escalates: $escalated")
            assertEquals("killed", escalated.textValue("reason"))
        }
    }

    /** `tests/m1.rs::rm_removes_only_finished_terminals`. */
    @Test
    fun rmRemovesOnlyFinishedTerminals() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val launched = call(conn, 1, "terminal.run", """{"argv":["sleep","60"]}""")
            val address = launched.objectValue("result")!!.textValue("address")!!

            val live = call(conn, 2, "terminal.rm", terminalParams(address))
            assertEquals(-32000, live.errorCode())
            assertEquals("live", live.errorKind(), "a live terminal cannot be removed: $live")

            call(conn, 3, "terminal.kill", terminalParams(address))
            awaitRecord(conn, 4, address) { it.textValue("state") == "finished" }

            val removed = call(conn, 5, "terminal.rm", terminalParams(address)).objectValue("result")!!
            assertEquals(address, removed.textValue("removed"))

            val gone = call(conn, 6, "terminal.get", terminalParams(address))
            assertEquals(-32000, gone.errorCode())
            assertEquals("not_found", gone.errorKind())
        }
    }

    /**
     * `tests/m1.rs::names_are_unique_among_live_terminals` and
     * `tests/m1.rs::labels_are_stored_filtered_and_removed`.
     */
    @Test
    fun namesAndLabelsFollowTheRpcContract() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val worker =
                call(conn, 1, "terminal.run", """{"argv":["sleep","60"],"name":"worker"}""").objectValue("result")!!
            val first = worker.textValue("address")!!
            assertEquals("worker", worker.textValue("name"))

            val taken = call(conn, 2, "terminal.run", """{"argv":["sleep","60"],"name":"worker"}""")
            assertEquals(-32000, taken.errorCode())
            assertEquals("name_taken", taken.errorKind(), "a live name cannot repeat: $taken")

            listOf("a/b", "t9", "").forEach { name ->
                val bad = call(conn, 3, "terminal.run", """{"argv":["true"],"name":"$name"}""")
                assertEquals(-32602, bad.errorCode(), "a bad name is invalid params: $name")
                assertEquals("invalid_params", bad.errorKind(), "a bad name is invalid params: $name")
            }

            val labelled =
                call(
                    conn,
                    4,
                    "terminal.label",
                    """{"terminal":"$first","labels":{"rex.role":"reviewer","empty":""}}""",
                ).objectValue("result")!!
            assertEquals(mapOf("rex.role" to "reviewer"), labelsOf(labelled), "an empty label is dropped")

            val second =
                call(
                    conn,
                    5,
                    "terminal.run",
                    """{"argv":["sleep","60"],"labels":{"herdr.pane":"3"}}""",
                ).objectValue("result")!!
            assertEquals(mapOf("herdr.pane" to "3"), labelsOf(second))

            val filtered = call(conn, 6, "terminal.list", """{"labels":{"herdr.pane":"3"}}""").objectValue("result")!!
            val matches = filtered.arrayValue("terminals")!!.map { it.jsonObject }
            assertEquals(1, matches.size, "a label filter picks exactly one terminal: $filtered")
            assertEquals(second.textValue("address"), matches.first().textValue("address"))

            call(conn, 7, "terminal.label", """{"terminal":"$first","labels":{"rex.role":""}}""")
            val cleared = call(conn, 8, "terminal.get", terminalParams(first)).objectValue("result")!!
            assertEquals(emptyMap(), labelsOf(cleared), "an empty value removes the label: $cleared")

            call(conn, 9, "terminal.kill", terminalParams(first))
            awaitRecord(conn, 10, first) { it.textValue("state") == "finished" }
            val reused =
                call(conn, 11, "terminal.run", """{"argv":["sleep","60"],"name":"worker"}""").objectValue("result")!!
            assertNotEquals(first, reused.textValue("address"), "a finished name can be reused")
            val old = call(conn, 12, "terminal.get", terminalParams(first)).objectValue("result")!!
            assertEquals("worker", old.textValue("name"), "the finished terminal keeps its name: $old")
        }
    }

    /** `tests/m1.rs::a_read_missing_history_says_so`. */
    @Test
    fun readSaysWhenHistoryIsMissing() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val launched =
                call(conn, 1, "terminal.run", """{"argv":["sh","-c","seq 1 20000; sleep 60"]}""")
            val address = launched.objectValue("result")!!.textValue("address")!!
            awaitReadText(conn, 2, address, "20000")

            val small = call(conn, 3, "terminal.read", """{"terminal":"$address","lines":10}""").objectValue("result")!!
            assertTrue(small["complete"]!!.jsonPrimitive.boolean, "ten lines fit the scrollback: $small")

            val bigReply = call(conn, 4, "terminal.read", """{"terminal":"$address","lines":30000}""")
            val big = bigReply.objectValue("result")!!
            assertTrue(!big["complete"]!!.jsonPrimitive.boolean, "the scrollback is shorter: $big")
            assertTrue(!big.textValue("text")!!.startsWith("1\n"), "missing history is not invented: $big")

            call(conn, 5, "terminal.kill", terminalParams(address))
            awaitRecord(conn, 6, address) { it.textValue("state") == "finished" }
            val finishedReply = call(conn, 7, "terminal.read", """{"terminal":"$address","lines":30000}""")
            val finished = finishedReply.objectValue("result")!!
            assertTrue(!finished["complete"]!!.jsonPrimitive.boolean, "a finished read still says so: $finished")
        }
    }

    private fun call(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        method: String,
        params: String,
    ): JsonObject = conn.callJson(id, method, params)

    private fun awaitRecord(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        address: String,
        deadlineMillis: Long = DEFAULT_MILLIS,
        predicate: (JsonObject) -> Boolean,
    ): JsonObject {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(deadlineMillis)
        var last: JsonObject? = null
        while (System.nanoTime() < deadline) {
            last = call(conn, id, "terminal.get", terminalParams(address)).objectValue("result")!!
            if (predicate(last)) return last
            Thread.sleep(POLL_MILLIS)
        }
        throw AssertionError("$address never matched; the last record was $last")
    }

    private fun terminalParams(address: String): String = """{"terminal":"$address"}"""

    private fun argvOf(record: JsonObject): List<String> {
        val argv = record.arrayValue("argv") ?: return emptyList()
        return argv.map { it.jsonPrimitive.content }
    }

    private fun labelsOf(record: JsonObject): Map<String, String> {
        val labels = record.objectValue("labels") ?: return emptyMap()
        return labels.mapValues { it.value.jsonPrimitive.content }
    }

    private companion object {
        const val DEFAULT_MILLIS = 10_000L
        const val POLL_MILLIS = 50L
    }
}
