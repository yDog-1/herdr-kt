package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.events.DocEvent
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.LabelsEvent
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The event and status half of the pinned wire contract, observed through the isolated fixture.
 *
 * Assertions are taken from the listed class B rows, which need the SDK session to close. These
 * tests verify the pinned Core's wire behavior only; see `docs/inventory/kotlin-b-plan.md` for the
 * uncovered assertions per row.
 */
class PinnedCoreEventsContractTest {
    /** `tests/m3.rs::status_words_and_turns_are_kept_exactly_and_reset_on_exit`. */
    @Test
    fun statusWordsAndTurnsAreKeptExactlyAndResetOnExit() {
        PinnedCoreFixture.start().use { core ->
            val conn = core.connect()
            val script =
                "r state=idle; w a; r state=working:app=fake:progress=40; w b; " +
                    "r state=done:msg=QWxsIGRvbmU=; w c; r state=working; w d; exit 3"
            val body = statusScript(core, script)
            val run = conn.callJson(1, "terminal.run", """{"argv":["sh","-c",${jsonQuoted(body)}]}""")
            val address = run.objectValue("result")!!.textValue("address")!!

            val idle = awaitRecord(conn, 2, address) { it.report()?.textValue("state") == "idle" }
            assertEquals(0, idle.intValue("turn"), "an idle report starts no turn: $idle")
            assertEquals(true, idle["reported"]!!.jsonPrimitive.boolean, "a program that reported says so: $idle")

            core.touch("a")
            val working = awaitRecord(conn, 3, address) { it.report()?.textValue("state") == "working" }
            assertEquals("fake", working.report()!!.textValue("app"))
            assertEquals(40, working.report()!!.intValue("progress"))

            core.touch("b")
            val done = awaitRecord(conn, 4, address) { it.report()?.textValue("state") == "done" }
            assertEquals("All done", done.report()!!.textValue("msg"), "msg is base64 on the wire: $done")
            assertEquals(1, done.intValue("turn"), "done ends the first turn: $done")
            assertFalse("app" in done.report()!!, "a report replaces its record completely: $done")

            core.touch("c")
            awaitRecord(conn, 5, address) { it.report()?.textValue("state") == "working" }
            core.touch("d")
            val finished = awaitRecord(conn, 6, address) { it.textValue("state") == "finished" }
            assertEquals("null", finished["status"]!!.jsonPrimitive.content, "exit resets the status: $finished")
            assertEquals(2, finished.intValue("turn"), "the second turn is kept: $finished")
            assertEquals(3, finished.intValue("exit_code"))
        }
    }

    /**
     * `tests/m3.rs::a_subscriber_that_falls_behind_gets_missed_and_a_snapshot`.
     *
     * The slow connection reads nothing while the flood runs, so its queue fills. Core answers with
     * `missed` and a fresh snapshot instead of the backlog. The upstream test keeps reading until it
     * sees the final `done` state either as an event or inside a later `missed` snapshot, because the
     * first snapshot Core builds may still describe the flood in progress.
     */
    @Test
    fun slowSubscriberGetsMissedAndAFreshSnapshot() {
        PinnedCoreFixture.start(mapOf("HC_HEARTBEAT_MS" to "100")).use { core ->
            val slow = core.connect()
            val snapshot = slow.callJson(1, "events.subscribe").objectValue("result")!!
            assertEquals(0, snapshot.arrayValue("terminals")!!.size, "a fresh session is empty: $snapshot")
            val snapshotSeq = snapshot.longValue("seq")!!

            val control = core.connect()
            val flood = "r state=working:progress=0; r state=working:progress=1"
            val loop = "i=0; while [ \$i -lt 3000 ]; do $flood; i=\$((i+1)); done"
            val body = statusScript(core, "$loop; r state=done; sleep 60")
            val run = control.callJson(1, "terminal.run", """{"argv":["sh","-c",${jsonQuoted(body)}]}""")
            val address = run.objectValue("result")!!.textValue("address")!!
            awaitRecord(control, 2, address) { it.report()?.textValue("state") == "done" }

            var lastSeq = snapshotSeq
            var firstMissedSeq: Long? = null
            var doneSeq: Long? = null
            val caughtUpDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (doneSeq == null) {
                assertTrue(System.nanoTime() < caughtUpDeadline, "no final state after the flood within 30 s")
                val notice = slow.readJsonLine()
                val params = notice.objectValue("params")!!
                when (notice.textValue("method")) {
                    "event" -> {
                        val seq = params.longValue("seq")!!
                        if (seq <= lastSeq) continue
                        lastSeq = seq
                        if (params.isDoneStatusOf(address)) doneSeq = seq
                    }

                    "missed" -> {
                        assertFalse("id" in notice, "notifications carry no ID: $notice")
                        val seq = params.longValue("seq")!!
                        assertTrue(seq >= lastSeq, "the snapshot cannot lag preceding events: $seq < $lastSeq")
                        if (firstMissedSeq == null) firstMissedSeq = seq
                        lastSeq = seq
                        val done =
                            params.arrayValue("terminals")!!.map { it.jsonObject }.any {
                                it.textValue("address") == address && it.report()?.textValue("state") == "done"
                            }
                        if (done) doneSeq = seq
                    }
                }
            }

            val missedSeq = assertNotNull(firstMissedSeq, "the fixture must not fall behind silently")
            assertTrue(missedSeq > PLAIN_QUEUE, "only $PLAIN_QUEUE events fit before it is behind: $missedSeq")

            val started = System.nanoTime()
            val beatDeadline = started + TimeUnit.SECONDS.toNanos(5)
            var beat: JsonObject? = null
            while (beat == null) {
                assertTrue(System.nanoTime() < beatDeadline, "no heartbeat within 5 s")
                val notice = slow.readJsonLine()
                if (notice.textValue("method") == "heartbeat") beat = notice.objectValue("params")!!
            }
            assertTrue(beat.longValue("seq")!! >= doneSeq, "the beat carries what the subscriber now knows")
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue(elapsedMs < 2_000, "HC_HEARTBEAT_MS=100 must beat within 2 s, took $elapsedMs ms")
        }
    }

    /** `crates/herdr-core/src/events.rs::a_document_subscriber_hears_the_names_it_named`. */
    @Test
    fun documentSubscriberHearsTheNamesItNamed() {
        PinnedCoreFixture.start(FOREGROUND_OFF).use { core ->
            val control = core.connect()
            val subscriber = core.connect()
            val base = subscriber.subscribe("""{"docs":["app","job.*"]}""")
            assertTrue(base["channel"] is JsonNull, "a plain subscription has a null channel: $base")
            assertEquals(0, base.arrayValue("terminals")!!.size, "documents alone ask for no terminal: $base")

            control.docSet("app2")
            control.docSet("app")
            val exact = subscriber.nextEvent()
            assertEquals("doc", exact.textValue("type"), "only a named document arrives: $exact")
            assertEquals("app", exact.objectValue("data")!!.textValue("name"))
            assertEquals(1, exact.objectValue("data")!!.intValue("version"))
            assertEquals(
                base.longValue("seq")!! + 2,
                exact.longValue("seq"),
                "app2 still raised the sequence, so Core sent and filtered it: $exact",
            )
            assertFalse("terminal" in exact, "a doc event names no terminal: $exact")

            control.docSet("jobs")
            control.docSet("job.7")
            control.docSet("job.")
            val dotted = subscriber.nextEvent()
            assertEquals(
                "job.7",
                dotted.objectValue("data")!!.textValue("name"),
                "a trailing star is a prefix: $dotted",
            )
            assertEquals(
                exact.longValue("seq")!! + 2,
                dotted.longValue("seq"),
                "jobs is not under the job. prefix and was filtered: $dotted",
            )
            val emptyTail = subscriber.nextEvent()
            assertEquals(
                "job.",
                emptyTail.objectValue("data")!!.textValue("name"),
                "an empty tail matches the prefix: $emptyTail",
            )
            assertEquals(dotted.longValue("seq")!! + 1, emptyTail.longValue("seq"))
        }
    }

    @Test
    fun typedDocumentSubscriberHearsExactNamesAndPrefixes() {
        PinnedCoreFixture.start(FOREGROUND_OFF).use { core ->
            runBlocking {
                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                try {
                    val subscription = Events.subscribe(session, docs = listOf("app", "job.*"))
                    for (name in listOf("app2", "app", "jobs", "job.7", "job.")) {
                        DocSetRpc.set(session, name = name, value = JsonPrimitive(name), version = 0uL)
                    }
                    withTimeout(10_000) {
                        val exact = assertIs<DocEvent>(subscription.receive())
                        val dotted = assertIs<DocEvent>(subscription.receive())
                        val emptyTail = assertIs<DocEvent>(subscription.receive())
                        assertEquals("app", exact.name)
                        assertEquals("job.7", dotted.name)
                        assertEquals("job.", emptyTail.name)
                        assertEquals(exact.seq + 2uL, dotted.seq)
                        assertEquals(dotted.seq + 1uL, emptyTail.seq)
                    }
                } finally {
                    session.close()
                }
            }
        }
    }

    /** `crates/herdr-core/src/events.rs::no_names_means_every_document_unless_a_terminal_is_selected`. */
    @Test
    fun documentsAreHeardUnlessATerminalIsSelected() {
        PinnedCoreFixture.start(FOREGROUND_OFF).use { core ->
            val control = core.connect()
            val terminal = control.run("""{"argv":["sleep","100"]}""").textValue("address")!!

            val everything = core.connect()
            val allBase = everything.subscribe("{}")
            assertEquals(listOf(terminal), addresses(allBase), "everything includes the live terminal: $allBase")
            control.docSet("anything")
            val heard = everything.nextEvent()
            assertEquals("doc", heard.textValue("type"), "naming no document hears every one: $heard")
            assertEquals("anything", heard.objectValue("data")!!.textValue("name"))

            val selected = core.connect()
            val selectedBase = selected.subscribe("""{"terminal":"$terminal"}""")
            control.docSet("other")
            control.label(terminal, """{"x":"1"}""")
            val labels = selected.nextEvent()
            assertEquals("labels", labels.textValue("type"), "a terminal selection excludes unnamed documents: $labels")
            assertEquals(
                selectedBase.longValue("seq")!! + 2,
                labels.longValue("seq"),
                "the document still raised the sequence, so the filter dropped it: $labels",
            )

            val both = core.connect()
            val bothBase = both.subscribe("""{"terminal":"$terminal","docs":["named"]}""")
            control.docSet("named")
            control.label(terminal, """{"x":"2"}""")
            val document = both.nextEvent()
            assertEquals("doc", document.textValue("type"), "a named document is heard beside a terminal: $document")
            assertEquals("named", document.objectValue("data")!!.textValue("name"))
            assertEquals(bothBase.longValue("seq")!! + 1, document.longValue("seq"))
            val second = both.nextEvent()
            assertEquals("labels", second.textValue("type"))
            assertEquals(bothBase.longValue("seq")!! + 2, second.longValue("seq"))
        }
    }

    /** `crates/herdr-core/src/events.rs::naming_documents_alone_asks_for_documents_alone`. */
    @Test
    fun namingDocumentsAsksForDocumentsAlone() {
        PinnedCoreFixture.start(FOREGROUND_OFF).use { core ->
            runBlocking {
                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                try {
                    val terminal = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "100"))).address
                    val documentsOnly = Events.subscribe(session, docs = listOf("app"))
                    val both = Events.subscribe(session, terminal = terminal, docs = listOf("app"))
                    assertTrue(documentsOnly.snapshot.terminals.isEmpty())
                    assertEquals(listOf(terminal), both.snapshot.terminals.map { it.address })

                    TerminalLabelRpc.label(session, terminal = terminal, labels = mapOf("a" to "1"))
                    DocSetRpc.set(session, name = "app", value = JsonPrimitive("first"), version = 0uL)
                    withTimeout(10_000) {
                        val labels = assertIs<LabelsEvent>(both.receive())
                        assertEquals(terminal, labels.terminal)
                        assertEquals("1", labels.labels["a"])
                        val bothDocument = assertIs<DocEvent>(both.receive())
                        val document = assertIs<DocEvent>(documentsOnly.receive())
                        assertEquals("app", document.name)
                        assertEquals(1uL, document.version)
                        assertEquals(document.seq, bothDocument.seq)
                        assertTrue(labels.seq < document.seq)
                    }

                    val terminalsOnly = Events.subscribe(session, terminal = terminal)
                    val everything = Events.subscribe(session)
                    assertEquals(listOf(terminal), terminalsOnly.snapshot.terminals.map { it.address })
                    assertEquals(listOf(terminal), everything.snapshot.terminals.map { it.address })

                    DocSetRpc.set(session, name = "anything", value = JsonPrimitive("other"), version = 0uL)
                    DocSetRpc.set(session, name = "app", value = JsonPrimitive("second"), version = 1uL)
                    TerminalLabelRpc.label(session, terminal = terminal, labels = mapOf("a" to "2"))
                    withTimeout(10_000) {
                        val document = assertIs<DocEvent>(both.receive())
                        assertEquals("app", document.name)
                        assertEquals(2uL, document.version)
                        val labels = assertIs<LabelsEvent>(both.receive())
                        assertEquals(terminal, labels.terminal)
                        assertEquals("2", labels.labels["a"])
                        val filtered = assertIs<DocEvent>(documentsOnly.receive())
                        assertEquals(document.seq, filtered.seq)
                        val otherDocument =
                            assertIs<DocEvent>(everything.receive(), "default includes unnamed documents")
                        assertEquals("anything", otherDocument.name)
                        val defaultDocument = assertIs<DocEvent>(everything.receive(), "default includes the document")
                        assertEquals(document.seq, defaultDocument.seq)
                        val defaultLabels = assertIs<LabelsEvent>(everything.receive(), "default includes the terminal")
                        assertEquals(labels.seq, defaultLabels.seq)
                        val terminalLabels =
                            assertIs<LabelsEvent>(
                                terminalsOnly.receive(),
                                "terminal-only excludes the preceding document",
                            )
                        assertEquals(terminal, terminalLabels.terminal)
                        assertEquals(labels.seq, terminalLabels.seq)
                    }
                } finally {
                    session.close()
                }
            }
        }
    }

    /** `crates/herdr-core/tests/m3.rs::filters_pick_terminals_by_address_or_label`. */
    @Test
    fun filtersPickTerminalsByAddressOrLabel() {
        PinnedCoreFixture.start(FOREGROUND_OFF).use { core ->
            val control = core.connect()
            val labelledRun = """{"argv":["sleep","100"],"labels":{"team":"red","role":"web"}}"""
            val labelled = control.run(labelledRun).textValue("address")!!
            val unlabelled = control.run("""{"argv":["sleep","100"]}""").textValue("address")!!

            val byAddress = core.connect()
            val addressBase = byAddress.subscribe("""{"terminal":"$unlabelled"}""")
            assertEquals(
                listOf(unlabelled),
                addresses(addressBase),
                "an address filter snapshots its terminal: $addressBase",
            )

            val byLabel = core.connect()
            val labelBase = byLabel.subscribe("""{"labels":{"team":"red"}}""")
            assertEquals(listOf(labelled), addresses(labelBase), "only the labelled terminal matches: $labelBase")

            control.label(labelled, """{"n":"1"}""")
            control.label(unlabelled, """{"n":"1"}""")
            val addressEvent = byAddress.nextEvent()
            assertEquals(
                "labels",
                addressEvent.textValue("type"),
                "a label change is the fact an address filter hears: $addressEvent",
            )
            assertEquals(
                unlabelled,
                addressEvent.textValue("terminal"),
                "an address filter hears only its terminal: $addressEvent",
            )
            assertEquals(
                addressBase.longValue("seq")!! + 2,
                addressEvent.longValue("seq"),
                "the other terminal raised the sequence and was filtered: $addressEvent",
            )
            val labelEvent = byLabel.nextEvent()
            assertEquals("labels", labelEvent.textValue("type"))
            assertEquals(labelled, labelEvent.textValue("terminal"), "a label filter hears its terminal: $labelEvent")
            assertEquals(labelBase.longValue("seq")!! + 1, labelEvent.longValue("seq"))
            control.label(labelled, """{"n":"2"}""")
            val later = byLabel.nextEvent()
            assertEquals("labels", later.textValue("type"))
            assertEquals(labelled, later.textValue("terminal"))
            assertEquals(
                labelBase.longValue("seq")!! + 3,
                later.longValue("seq"),
                "the unlabelled terminal's fact was filtered: $later",
            )

            val bothLabels = core.connect()
            assertEquals(
                listOf(labelled),
                addresses(bothLabels.subscribe("""{"labels":{"team":"red","role":"web"}}""")),
                "every named label must match",
            )
            val noLabel = core.connect()
            assertEquals(emptyList(), addresses(noLabel.subscribe("""{"labels":{"team":"blue"}}""")))

            val unknown = core.connect().call("events.subscribe", """{"terminal":"t99"}""")
            assertEquals(-32000, unknown.errorCode(), "an unknown terminal is refused: $unknown")
            assertEquals("not_found", unknown.errorKind())
        }
    }

    /**
     * Extra wire evidence with no single pinned row. `schema/README.md` promises `children_of`
     * ("Only children of this terminal") and the `record` a `labels` event carries when a terminal
     * newly matches the filter, which an SDK subscriber needs to add that terminal.
     */
    @Test
    fun childrenOfFiltersTerminalsAndNewlyMatchingRecordsArrive() {
        PinnedCoreFixture.start(FOREGROUND_OFF).use { core ->
            val control = core.connect()
            val parent = control.run("""{"argv":["sleep","100"]}""").textValue("address")!!
            val child = control.run("""{"argv":["sleep","100"],"parent":"$parent"}""").textValue("address")!!

            val kids = core.connect()
            val base = kids.subscribe("""{"children_of":"$parent"}""")
            assertEquals(listOf(child), addresses(base), "only a child matches the parent filter: $base")
            control.label(parent, """{"k":"1"}""")
            control.label(child, """{"k":"1"}""")
            val fact = kids.nextEvent()
            assertEquals(child, fact.textValue("terminal"), "the parent's own fact is not a child fact: $fact")
            assertEquals(base.longValue("seq")!! + 2, fact.longValue("seq"))

            val late = core.connect()
            val lateBase = late.subscribe("""{"labels":{"late":"yes"}}""")
            assertEquals(emptyList(), addresses(lateBase))
            control.docSet("unwatched")
            control.label(parent, """{"late":"yes"}""")
            val arrived = late.nextEvent()
            assertEquals("labels", arrived.textValue("type"), "a terminal that newly matches is announced: $arrived")
            assertEquals(
                lateBase.longValue("seq")!! + 2,
                arrived.longValue("seq"),
                "a label filter excludes documents, which still raise the sequence: $arrived",
            )
            val record =
                assertNotNull(
                    arrived.objectValue("data")!!.objectValue("record"),
                    "with its whole record: $arrived",
                )
            assertEquals(parent, record.textValue("address"))

            control.label(parent, """{"late":""}""")
            val left = late.nextEvent()
            assertEquals(
                parent,
                left.textValue("terminal"),
                "a terminal that leaves the view still announces it: $left",
            )
            assertEquals(lateBase.longValue("seq")!! + 3, left.longValue("seq"))
            assertNull(left.objectValue("data")!!["record"], "a terminal that leaves the view carries no record: $left")
        }
    }

    private fun JsonObject.isDoneStatusOf(address: String): Boolean =
        textValue("type") == "status" &&
            textValue("terminal") == address &&
            objectValue("data")?.report()?.textValue("state") == "done"

    /** A record's `status` object, absent while it never reported and after its exit. */
    private fun JsonObject.report(): JsonObject? = this["status"] as? JsonObject

    /**
     * A shell script with `r <report>` to send OSC 7501 and `w <name>` to wait for a file in the
     * fixture tree, as the pinned `tests/common/mod.rs::script` helper does.
     */
    private fun statusScript(
        core: PinnedCoreFixture,
        body: String,
    ): String =
        """r(){ printf '\033]7501;%s\033\\' "${'$'}1"; }; """ +
            """w(){ while [ ! -e ${core.scratch}/${'$'}1 ]; do sleep 0.02; done; }; """ + body

    private fun PinnedCoreFixture.Connection.call(
        method: String,
        params: String = "{}",
    ): JsonObject = callJson(nextId++, method, params)

    private fun PinnedCoreFixture.Connection.subscribe(params: String): JsonObject {
        val reply = call("events.subscribe", params)
        return assertNotNull(reply.objectValue("result"), "events.subscribe was refused: $reply")
    }

    /** Reads the next `event` notification's params, skipping heartbeats and other notices. */
    private fun PinnedCoreFixture.Connection.nextEvent(): JsonObject {
        while (true) {
            val notice = readJsonLine()
            if (notice.textValue("method") == "event") return notice.objectValue("params")!!
        }
    }

    private fun PinnedCoreFixture.Connection.docSet(
        name: String,
        version: Int = 0,
    ) {
        val reply = call("doc.set", """{"name":"$name","value":{},"version":$version}""")
        assertNull(reply["error"], "doc.set $name failed: $reply")
    }

    private fun PinnedCoreFixture.Connection.label(
        terminal: String,
        labels: String,
    ) {
        val reply = call("terminal.label", """{"terminal":"$terminal","labels":$labels}""")
        assertNull(reply["error"], "terminal.label of $terminal failed: $reply")
    }

    private fun PinnedCoreFixture.Connection.run(params: String): JsonObject = call("terminal.run", params).result()

    private fun JsonObject.result(): JsonObject = assertNotNull(objectValue("result"), "no result in $this")

    private fun addresses(subscription: JsonObject): List<String?> =
        subscription.arrayValue("terminals")!!.map { it.jsonObject.textValue("address") }

    /** One id counter per test instance; ids only have to be unique within a connection. */
    private var nextId = 1

    private companion object {
        /**
         * Core's internal plain-mode queue bound at pin `d214843`
         * (`crates/herdr-core/src/events.rs::PLAIN_QUEUE`), not a client rule. The client's rule is
         * that a snapshot arrives instead of a backlog; this only rules out a `missed` sent early.
         */
        const val PLAIN_QUEUE = 1024L

        /**
         * The foreground poll writes a `foreground` event for every live terminal about twice a
         * second, and every event raises the global sequence even for a subscriber the filter
         * excludes. Left unpinned, it would shift the sequence gaps these tests read, so it is
         * pushed past every test's lifetime instead.
         */
        val FOREGROUND_OFF = mapOf("HC_FOREGROUND_MS" to "60000")
    }
}
