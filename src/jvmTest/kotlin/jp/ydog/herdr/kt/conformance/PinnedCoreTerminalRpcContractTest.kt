package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PinnedCoreTerminalRpcContractTest {
    /** `tests/m1.rs::runs_a_program_and_keeps_its_result_after_exit`. */
    @Test
    fun finishedRunKeepsItsResult() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(20_000) {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val session = HerdrSession.connect(transport, framed = false)
                    try {
                        val argv = listOf("sh", "-c", "echo hello; exit 3")
                        val run = TerminalRunRpc.run(session, argv = Optional.Value(argv), wait = Optional.Value(false))
                        assertEquals("t1", run.address)
                        assertEquals("live", run.state)
                        assertEquals(argv, run.argv)

                        var record = TerminalGetRpc.get(session, run.address)
                        while (record.state != "finished") {
                            delay(25)
                            record = TerminalGetRpc.get(session, run.address)
                        }
                        assertEquals(run.address, record.address)
                        assertEquals(OptionalNullable.Value(3), record.exitCode)
                        assertEquals(OptionalNullable.Value("exited"), record.reason)
                        assertEquals(argv, record.argv)

                        val read = TerminalReadRpc.read(session, run.address, lines = Optional.Value(100uL))
                        assertTrue(read.text.contains("hello"), read.text)

                        val hidden = TerminalListRpc.list(session)
                        assertTrue(hidden.terminals.isEmpty())
                        assertEquals(1uL, hidden.hiddenFinished)

                        val listed = TerminalListRpc.list(session, all = Optional.Value(true)).terminals.single()
                        assertEquals(run.address, listed.address)
                        assertEquals(record.exitCode, listed.exitCode)
                        assertEquals(record.reason, listed.reason)

                        val started =
                            TerminalRunRpc.run(
                                session,
                                argv = Optional.Value(listOf("true")),
                                wait = Optional.Value(false),
                            )
                        assertTrue(started.address.isNotBlank())
                    } finally {
                        session.close()
                    }
                }
            }
        }

    /** `tests/m1.rs::kill_hangs_up_then_escalates`. */
    @Test
    fun killHangsUpThenEscalates() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(20_000) {
                    val session = HerdrSession.connect(core.connectTransport(), framed = false)
                    try {
                        for ((signal, setup) in listOf(1 to "trap - HUP", 9 to "trap '' HUP TERM")) {
                            val ready = "ready-for-kill-$signal"
                            val argv = listOf("sh", "-c", "$setup && mkdir $ready && exec sleep 60")
                            val run =
                                TerminalRunRpc.run(
                                    session,
                                    argv = Optional.Value(argv),
                                    cwd = OptionalNullable.Value(core.scratch.toString()),
                                    wait = Optional.Value(false),
                                )
                            while (!Files.isDirectory(core.scratch.resolve(ready))) delay(25)

                            val killed = TerminalKillRpc.kill(session, run.address)
                            assertEquals(run.address, killed.address)
                            assertEquals("finished", killed.state)
                            assertEquals(OptionalNullable.Value("killed"), killed.reason)
                            assertEquals(OptionalNullable.Value(signal), killed.signal, setup)
                        }
                    } finally {
                        session.close()
                    }
                }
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
    fun namesAndLabelsFollowTheRpcContract() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(20_000) {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val session = HerdrSession.connect(transport, framed = false)
                    try {
                        val name = "worker"
                        val argv = listOf("sleep", "60")
                        val worker = runNamed(session, name, argv)
                        val first = worker.address
                        assertEquals(OptionalNullable.Value(name), worker.name)

                        val taken = assertFailsWith<RpcException> { runNamed(session, name, argv) }
                        assertEquals(-32000, taken.code)
                        assertEquals("name_taken", taken.kind())

                        for (bad in listOf("a/b", "t9", "")) {
                            val invalid =
                                assertFailsWith<RpcException>("name: '$bad'") {
                                    runNamed(session, bad, listOf("true"))
                                }
                            assertEquals(-32602, invalid.code, "name: '$bad'")
                            assertEquals("invalid_params", invalid.kind(), "name: '$bad'")
                        }
                        assertEquals(first, TerminalGetRpc.get(session, name).address)

                        assertLabels(core.connect(), first)

                        assertEquals("finished", TerminalKillRpc.kill(session, name).state)
                        val reused = runNamed(session, name, argv).address
                        assertNotEquals(first, reused, "a finished name can be reused")
                        assertEquals(reused, TerminalGetRpc.get(session, name).address)
                        assertEquals(OptionalNullable.Value(name), TerminalGetRpc.get(session, first).name)
                    } finally {
                        session.close()
                    }
                }
            }
        }

    private suspend fun runNamed(
        session: HerdrSession,
        name: String,
        argv: List<String>,
    ) = TerminalRunRpc.run(
        session,
        argv = Optional.Value(argv),
        name = OptionalNullable.Value(name),
        wait = Optional.Value(false),
    )

    private fun RpcException.kind(): String? =
        data
            ?.jsonObject
            ?.get("kind")
            ?.jsonPrimitive
            ?.content

    private fun assertLabels(
        conn: PinnedCoreFixture.Connection,
        first: String,
    ) {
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
    }

    /** `tests/m1.rs::labels_are_stored_filtered_and_removed`. */
    @Test
    fun typedLabelsAreStoredFilteredAndRemoved() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(20_000) {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val session = HerdrSession.connect(transport, framed = false)
                    try {
                        val role = "rex.role" to "reviewer"
                        val pane = "herdr.pane" to "3"
                        val argv = Optional.Value(listOf("sleep", "60"))
                        val started =
                            TerminalRunRpc.run(
                                session,
                                argv = argv,
                                labels = Optional.Value(mapOf(role, "empty" to "")),
                                wait = Optional.Value(false),
                            )
                        val first = started.address
                        assertEquals(mapOf(role), TerminalGetRpc.get(session, first).labels)

                        for (label in listOf(role, pane)) {
                            TerminalRunRpc.run(
                                session,
                                argv = argv,
                                labels = Optional.Value(mapOf(label)),
                                wait = Optional.Value(false),
                            )
                        }
                        TerminalLabelRpc.label(session, labels = mapOf(pane), terminal = first)
                        val filtered = TerminalListRpc.list(session, labels = Optional.Value(mapOf(role, pane)))
                        assertEquals(listOf(first), filtered.terminals.map { it.address })

                        TerminalLabelRpc.label(session, labels = mapOf("rex.role" to ""), terminal = first)
                        assertEquals(mapOf(pane), TerminalGetRpc.get(session, first).labels)
                    } finally {
                        session.close()
                    }
                }
            }
        }

    /** `tests/m1.rs::a_read_missing_history_says_so`. */
    @Test
    fun readSaysWhenHistoryIsMissing() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(20_000) {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val session = HerdrSession.connect(transport, framed = false)
                    try {
                        val run =
                            TerminalRunRpc.run(
                                session,
                                argv = Optional.Value(listOf("sh", "-c", "seq 1 20000; sleep 100")),
                                wait = Optional.Value(false),
                            )
                        val address = run.address
                        while (true) {
                            val read = TerminalReadRpc.read(session, address, lines = Optional.Value(100uL))
                            if (read.text.contains("20000")) break
                            delay(25)
                        }

                        val short = TerminalReadRpc.read(session, address, lines = Optional.Value(10uL))
                        assertTrue(short.complete, "ten lines fit the scrollback")

                        val live = TerminalReadRpc.read(session, address, lines = Optional.Value(30_000uL))
                        assertFalse(live.text.startsWith("1\n"), "older lines were dropped")
                        assertFalse(live.complete, "the live read reports missing history")

                        TerminalKillRpc.kill(session, address)
                        while (TerminalGetRpc.get(session, address).state != "finished") {
                            delay(25)
                        }
                        val finished = TerminalReadRpc.read(session, address, lines = Optional.Value(30_000uL))
                        assertFalse(finished.complete, "the finished read still reports missing history")
                    } finally {
                        session.close()
                    }
                }
            }
        }

    private fun call(
        conn: PinnedCoreFixture.Connection,
        id: Int,
        method: String,
        params: String,
    ): JsonObject = conn.callJson(id, method, params)

    private fun terminalParams(address: String): String = """{"terminal":"$address"}"""

    private fun labelsOf(record: JsonObject): Map<String, String> {
        val labels = record.objectValue("labels") ?: return emptyMap()
        return labels.mapValues { it.value.jsonPrimitive.content }
    }
}
