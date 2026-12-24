package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.compat.herdrapp.DocumentSource
import jp.ydog.herdr.kt.compat.herdrapp.HerdrAppLayout
import jp.ydog.herdr.kt.compat.herdrapp.LayoutNode
import jp.ydog.herdr.kt.compat.herdrapp.LayoutSnapshot
import jp.ydog.herdr.kt.compat.herdrapp.LayoutWatchState
import jp.ydog.herdr.kt.conformance.PinnedCoreFixture.Companion.CONTROL_CHANNEL
import jp.ydog.herdr.kt.conformance.PinnedCoreFixture.Companion.DATA
import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HerdrAppLayoutWatchCoreInteropTest {
    @Test
    fun watchesTerminalLifecycleAndDocumentMovesWithoutWriting(): Unit =
        runBlocking {
            PinnedCoreFixture.start(mapOf("HC_HEARTBEAT_MS" to "100")).use { core ->
                val control = HerdrSession.connect(core.connectTransport())
                try {
                    val transport = WatchWire(core.connectTransport())
                    val observer = HerdrSession.connect(transport, framed = true)
                    try {
                        val initial = document("Work", """{"id":"inbox","name":"Inbox"}""")
                        val seeded = DocSetRpc.set(control, DOC, initial, 0uL)
                        val latest = MutableStateFlow<LayoutWatchState?>(null)
                        transport.recording = true
                        val watcher = launch { HerdrAppLayout.watch(observer).collect { latest.value = it } }
                        try {
                            latest.awaitLayout("initial Inbox tab") {
                                it.source == DocumentSource.SUPPORTED && it.tab("inbox")?.name == "Inbox"
                            }
                            assertIdleReads(transport)
                            assertDocument(control, seeded.version, initial)
                            latest.exerciseChanges(control, seeded.version)
                        } finally {
                            watcher.cancelAndJoin()
                        }
                        val methods = transport.methods()
                        assertTrue("events.subscribe" in methods, "observer did not subscribe: $methods")
                        assertTrue(methods.all { it in READ_METHODS }, "observer request methods: $methods")
                    } finally {
                        observer.close()
                    }
                } finally {
                    control.close()
                }
            }
        }

    private suspend fun MutableStateFlow<LayoutWatchState?>.exerciseChanges(
        control: HerdrSession,
        initialRevision: ULong,
    ) {
        val address =
            TerminalRunRpc
                .run(
                    control,
                    argv = Optional.Value(listOf("sleep", "60")),
                    keep = Optional.Value(true),
                    labels = Optional.Value(mapOf("herdr.space" to "work", "herdr.tab" to "inbox")),
                    wait = Optional.Value(false),
                ).address
        awaitLayout("live terminal in Inbox") { layout ->
            val terminal = layout.tab("inbox")?.labelOnlyTerminals?.singleOrNull()
            terminal?.address == address && terminal.state == "live"
        }

        val moved =
            document(
                "Renamed work",
                """
                {"id":"archive","name":"Archive",
                 "root":{"id":"pane","type":"block","content":{"terminal":"$address"}}}
                """.trimIndent(),
            )
        val updated = DocSetRpc.set(control, DOC, moved, initialRevision)
        assertEquals(initialRevision + 1uL, updated.version)
        val relocated =
            awaitLayout("terminal moved to Archive") { layout ->
                layout.tab("archive")?.name == "Archive" && layout.pane()?.terminal?.address == address
            }
        val space = relocated.spaces.single()
        assertEquals("Renamed work", space.name)
        val tab = space.tabs.single()
        assertEquals("archive", tab.id)
        assertTrue(tab.labelOnlyTerminals.isEmpty())

        TerminalKillRpc.kill(control, address)
        awaitLayout("finished terminal retained in its pane") { it.pane()?.terminal?.state == "finished" }
        TerminalRmRpc.rm(control, address)
        awaitLayout("removed terminal left an unresolved pane") { layout ->
            val pane = layout.pane()
            pane?.address?.value == address && pane.terminal == null
        }
        assertDocument(control, updated.version, moved)
    }

    private suspend fun MutableStateFlow<LayoutWatchState?>.awaitLayout(
        expectation: String,
        matches: (LayoutSnapshot) -> Boolean,
    ): LayoutSnapshot {
        val matched = withTimeoutOrNull(10_000) { filterNotNull().mapNotNull { it.layout }.first(matches) }
        return assertNotNull(matched, "Expected $expectation; latest state: $value")
    }

    private suspend fun assertDocument(
        control: HerdrSession,
        revision: ULong,
        value: JsonElement,
    ) {
        val stored = DocGetRpc.get(control, DOC)
        assertEquals(revision, stored.version)
        assertEquals(value, stored.value)
    }

    private suspend fun assertIdleReads(transport: WatchWire) {
        val before = transport.methods().groupingBy { it }.eachCount()
        // Sample five configured heartbeat intervals; scripted tests cover exact request counts.
        delay(500)
        val after = transport.methods().groupingBy { it }.eachCount()
        val idle = READ_METHODS.associateWith { after.getOrDefault(it, 0) - before.getOrDefault(it, 0) }
        println("Herdr App layout watch idle RPCs (500 ms): $idle")
        assertTrue(idle.values.all { it == 0 }, "idle RPCs: $idle")
    }

    private fun LayoutSnapshot.tab(id: String) = spaces.singleOrNull()?.tabs?.firstOrNull { it.id == id }

    private fun LayoutSnapshot.pane() = tab("archive")?.root as? LayoutNode.TerminalPane

    private fun document(
        spaceName: String,
        tab: String,
    ): JsonElement =
        Json.parseToJsonElement(
            """{"spaces":[{"id":"work","name":"$spaceName","tabs":[$tab]}],"fixture_marker":true}""",
        )

    private class WatchWire(
        private val delegate: ByteStreamTransport,
    ) : ByteStreamTransport by delegate {
        private val output = ByteArrayOutputStream()

        @Volatile
        var recording = false

        override suspend fun write(
            source: ByteArray,
            offset: Int,
            length: Int,
        ): Int =
            delegate.write(source, offset, length).also { count ->
                if (recording && count > 0) output.write(source, offset, count)
            }

        fun methods(): List<String> =
            BinaryFrameCodec()
                .feed(output.toByteArray())
                .filter { it.isControlData() }
                .map { frame ->
                    val request = Json.parseToJsonElement(frame.payload.decodeToString()).jsonObject
                    request.getValue("method").jsonPrimitive.content
                }

        private fun BinaryFrame.isControlData() = channel.toInt() == CONTROL_CHANNEL && kind.toInt() == DATA
    }

    private companion object {
        const val DOC = "herdr-app"
        val READ_METHODS = setOf("events.subscribe", "terminal.list", "doc.get")
    }
}
