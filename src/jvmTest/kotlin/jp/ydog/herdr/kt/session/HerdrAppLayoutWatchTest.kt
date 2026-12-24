package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.compat.herdrapp.DocumentSource
import jp.ydog.herdr.kt.compat.herdrapp.HerdrAppLayout
import jp.ydog.herdr.kt.compat.herdrapp.LayoutNode
import jp.ydog.herdr.kt.compat.herdrapp.LayoutWatchConnection
import jp.ydog.herdr.kt.compat.herdrapp.LayoutWatchSource
import jp.ydog.herdr.kt.compat.herdrapp.LayoutWatchState
import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class HerdrAppLayoutWatchTest {
    @Test
    fun documentInvalidationDuringInitialReadSchedulesAnotherRead() =
        watchTest {
            start()
            initialReads(terminal("t1"), document("before")) { request ->
                if (request.methodName() == GET_DOCUMENT) documentChanged(1)
            }
            reply(request(GET_DOCUMENT), document("after"))

            assertEquals(
                "after",
                ready(document("after"), "t1")
                    .layout
                    ?.spaces
                    ?.single()
                    ?.name,
            )
            assertReadCounts(lists = 1, documents = 2)
        }

    @Test
    fun terminalInvalidationsDuringLaterReadCoalesceIntoAFollowUp() =
        watchTest {
            seed(terminal("t1"))
            removed(1, "t1")
            val stale = request(LIST_TERMINALS)
            removed(2, "t2")
            removed(3, "t3")
            reply(stale, inventory(terminal("t2"), terminal("t3")))
            reply(request(LIST_TERMINALS), inventory(terminal("t4")))

            val state = awaitState { it.terminalAddresses() == listOf("t4") && it.layout != null }
            assertEquals(listOf("t4"), state.layout?.unplaced?.map { it.address })
            assertQuiet()
            assertReadCounts(lists = 3, documents = 1)
        }

    @Test
    fun idleHeartbeatsNeitherReadNorEmit() =
        watchTest {
            seed(terminal("t1"))
            repeat(3) { sendNotice("heartbeat", """{"seq":0}""") }

            assertQuiet()
            assertReadCounts(lists = 1, documents = 1)
        }

    @Test
    fun missedRefreshesBothSourcesInsteadOfUsingTheNoticeSnapshot() =
        watchTest {
            start()
            initialReads(terminal("t1"), document("before"))
            ready(document("before"), "t1")
            sendNotice("missed", """{"seq":10,"terminals":[${terminal("notice-only")}]}""")
            initialReads(terminal("t2"), document("after"))

            val state = ready(document("after"), "t2")
            assertEquals(
                "after",
                state.layout
                    ?.spaces
                    ?.single()
                    ?.name,
            )
            assertEquals(listOf("t2"), state.layout?.unplaced?.map { it.address })
            assertReadCounts(lists = 2, documents = 2)
        }

    @Test
    fun connectionDropRetainsLastStateAndNewSessionStartsFromScratch() =
        watchTest {
            start()
            initialReads(terminal("old"), document("Old core"))
            val last = ready(document("Old core"), "old")
            removed(50, "old")
            request(LIST_TERMINALS) // Leave an old read unanswered across the connection loss.
            transport.endRead()

            val disconnected = awaitState { it.connection == LayoutWatchConnection.DISCONNECTED }
            assertEquals(last.copy(connection = LayoutWatchConnection.DISCONNECTED), disconnected)
            assertTrue(states.receiveCatching().isClosed, "the disconnected watcher must complete")
            assertReadCounts(lists = 2, documents = 1)

            withPeer {
                start()
                initialReads(terminal("new"), document("New core"))
                val fresh = ready(document("New core"), "new")
                assertEquals(LayoutWatchConnection.CONNECTED, fresh.connection)
                documentChanged(1)
                reply(request(GET_DOCUMENT), document("New core renamed"))
                val renamed = ready(document("New core renamed"), "new")
                assertEquals(
                    "New core renamed",
                    renamed.layout
                        ?.spaces
                        ?.single()
                        ?.name,
                )
                assertReadCounts(lists = 1, documents = 2)
            }
        }

    @Test
    fun failedDocumentRetainsItsValueAndReresolvesAgainstFreshTerminals() =
        watchTest {
            val original = document("retained", pane = "t1")
            start()
            initialReads(terminal("t1"), original)
            val before = ready(original, "t1")
            documentChanged(1)
            val stale = request(GET_DOCUMENT)
            removed(2, "gone")
            failRead(stale)

            val failed = awaitState { it.document is LayoutWatchSource.Failed }
            assertFailure(before.document, failed.document)
            assertEquals(before.layout, failed.layout)

            while (true) {
                val read = request()
                if (read.methodName() == LIST_TERMINALS) {
                    reply(read, inventory(terminal("t1", cols = 100)))
                    break
                }
                assertEquals(GET_DOCUMENT, read.methodName())
                failRead(read)
            }
            val updated =
                awaitState { it.document is LayoutWatchSource.Failed && it.pane()?.terminal?.cols == 100.toUShort() }
            assertFailure(before.document, updated.document)
            assertEquals(
                "retained",
                updated.layout
                    ?.spaces
                    ?.single()
                    ?.name,
            )
            assertEquals(DocumentSource.SUPPORTED, updated.layout?.source)

            val recovered = document("recovered", pane = "t1")
            reply(request(GET_DOCUMENT), recovered)
            assertEquals(
                "recovered",
                ready(recovered, "t1")
                    .layout
                    ?.spaces
                    ?.single()
                    ?.name,
            )
        }

    @Test
    fun terminalFailureIsNotEmptyButSuccessfulEmptyRemovesStaleTerminals() =
        watchTest {
            val before = seed(terminal("t1"))
            removed(1, "t1")
            failRead(request(LIST_TERMINALS))

            val failed = awaitState { it.terminals is LayoutWatchSource.Failed }
            assertFailure(before.terminals, failed.terminals)
            assertEquals(before.document, failed.document)
            assertEquals(listOf("t1"), failed.layout?.unplaced?.map { it.address })

            reply(request(LIST_TERMINALS), inventory())
            val empty = ready(EMPTY_DOCUMENT)
            assertEquals(emptyList(), empty.terminalAddresses())
            assertEquals(emptyList(), empty.layout?.unplaced)
            assertEquals(DocumentSource.SUPPORTED, empty.layout?.source)
            assertReadCounts(lists = 3, documents = 1)
        }

    @Test
    fun successfulNullDocumentUsesLabelFallback() =
        watchTest {
            val original = document("placed", pane = "t1")
            start()
            initialReads(terminal("t1", labels = """{"herdr.space":"fallback","herdr.tab":"tab"}"""), original)
            assertEquals("t1", ready(original, "t1").pane()?.terminal?.address)
            documentChanged(1)
            reply(request(GET_DOCUMENT), "null")

            val absent = awaitState { it.document == LayoutWatchSource.Fresh<JsonElement?>(null) && it.layout != null }
            val layout = assertNotNull(absent.layout)
            assertEquals(DocumentSource.ABSENT, layout.source)
            val space = layout.spaces.single()
            assertEquals("fallback", space.id)
            val tab = space.tabs.single()
            assertEquals("tab", tab.id)
            assertEquals(listOf("t1"), tab.labelOnlyTerminals.map { it.address })
            assertReadCounts(lists = 1, documents = 2)
        }

    @Test
    fun cancellationWhileSubscribeReplyIsPendingClosesTheAllocatedChannel() =
        watchTest {
            assertLoading()
            val subscribe = request(SUBSCRIBE)
            collector.cancel()
            subscribed(subscribe)
            acknowledgeClose()

            assertSharedSessionUsable()
            assertReadCounts(lists = 0, documents = 0)
        }

    @Test
    fun cancellationDuringPartialRpcWriteLeavesSharedSessionUsable() =
        watchTest {
            seed(terminal("t1"))
            partialWrite.arm()
            documentChanged(1)
            partialWrite.awaitRemainder()
            collector.cancel()
            partialWrite.release()

            val pending =
                select {
                    requests.onReceive { it }
                    collector.onJoin {
                        fail("watch ended without completing its channel-0 write: ${session.closeCause}")
                    }
                }
            assertEquals(GET_DOCUMENT, pending.methodName())
            acknowledgeClose()
            reply(pending, document("too late"))
            assertSharedSessionUsable()
        }

    @Test
    fun cancellationReleasesOnlyTheEventSubscription() =
        watchTest {
            seed(terminal("t1"))
            documentChanged(1)
            val pending = request(GET_DOCUMENT)
            collector.cancel()
            acknowledgeClose()

            reply(pending, document("too late"))
            assertSharedSessionUsable()
            assertReadCounts(lists = 1, documents = 2)
        }
}

private const val SUBSCRIBE = "events.subscribe"
private const val LIST_TERMINALS = "terminal.list"
private const val GET_DOCUMENT = "doc.get"
private const val EMPTY_DOCUMENT = "{}"
private const val EVENT_CHANNEL = 7u
private const val DATA: UByte = 0u
private const val CREDIT: UByte = 1u
private const val CLOSE: UByte = 2u
private const val TRANSIENT_ERROR = -32603

private fun watchTest(block: suspend WatchPeer.() -> Unit): Unit =
    runBlocking {
        withTimeout(5_000) { withPeer(block) }
    }

private suspend fun withPeer(block: suspend WatchPeer.() -> Unit) =
    coroutineScope {
        val requests = Channel<JsonObject>(Channel.UNLIMITED)
        val states = Channel<LayoutWatchState>(Channel.UNLIMITED)
        val transport =
            ScriptedTransport { request, _ ->
                if (request.methodName() == "hello") {
                    plainResult(request.requestId(), helloResult(framed = true))
                } else {
                    requests.send(request)
                    null
                }
            }
        val partialWrite = PartialRpcWrite(transport)
        val session = HerdrSession.connect(partialWrite, framed = true)
        val collector =
            launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    HerdrAppLayout.watch(session).collect { states.send(it) }
                } finally {
                    states.close()
                }
            }
        try {
            WatchPeer(transport, session, collector, requests, states, partialWrite).block()
        } finally {
            partialWrite.release()
            session.close()
            collector.cancelAndJoin()
        }
    }

private class WatchPeer(
    val transport: ScriptedTransport,
    val session: HerdrSession,
    val collector: Job,
    val requests: Channel<JsonObject>,
    val states: Channel<LayoutWatchState>,
    val partialWrite: PartialRpcWrite,
) {
    suspend fun start() {
        assertLoading()
        subscribed(request(SUBSCRIBE))
    }

    suspend fun assertLoading() {
        val initial = states.receiveCatching().getOrNull() ?: fail("watch completed without an initial state")
        assertEquals(LayoutWatchSource.Loading, initial.terminals)
        assertEquals(LayoutWatchSource.Loading, initial.document)
        assertNull(initial.layout)
    }

    suspend fun subscribed(request: JsonObject) {
        assertEquals(JsonObject(emptyMap()), request["params"])
        reply(request, """{"seq":0,"terminals":[],"channel":$EVENT_CHANNEL}""")
    }

    suspend fun acknowledgeClose() {
        val close = transport.awaitSentFrame { it.channel == EVENT_CHANNEL && it.kind == CLOSE }
        assertTrue(close.payload.isEmpty(), "client must send an empty subscription CLOSE")
        transport.respond(encodeFrame(EVENT_CHANNEL, CLOSE))
        collector.join()
        assertIs<ChannelEvent.Closed>(assertNotNull(session.stream(EVENT_CHANNEL)).receive())
    }

    suspend fun assertSharedSessionUsable() =
        coroutineScope {
            assertTrue(!session.isClosed, "cancelling the watcher must not close the caller's session")
            val unrelated = async { session.call("server.status") }
            reply(request("server.status"), """{"alive":true}""")
            assertEquals(Json.parseToJsonElement("""{"alive":true}"""), unrelated.await())
        }

    suspend fun seed(terminal: String): LayoutWatchState {
        start()
        initialReads(terminal, EMPTY_DOCUMENT)
        return ready(EMPTY_DOCUMENT, "t1")
    }

    suspend fun initialReads(
        terminal: String,
        document: String,
        beforeReply: suspend (JsonObject) -> Unit = {},
    ) {
        val results = mutableMapOf(LIST_TERMINALS to inventory(terminal), GET_DOCUMENT to documentResult(document))
        repeat(results.size) {
            val next = request()
            val result = assertNotNull(results.remove(next.methodName()), "unexpected read: $next")
            beforeReply(next)
            sendResult(next, result)
        }
    }

    suspend fun request(method: String? = null): JsonObject {
        val next = requests.receive()
        if (method != null) assertEquals(method, next.methodName())
        if (next.methodName() == GET_DOCUMENT) {
            assertEquals(Json.parseToJsonElement("""{"name":"herdr-app"}"""), next["params"])
        }
        return next
    }

    suspend fun reply(
        request: JsonObject,
        result: String,
    ) {
        sendResult(request, if (request.methodName() == GET_DOCUMENT) documentResult(result) else result)
    }

    private suspend fun sendResult(
        request: JsonObject,
        result: String,
    ) {
        transport.respond(encodeFrame(0u, DATA, """{"jsonrpc":"2.0","id":${request.requestId()},"result":$result}"""))
    }

    suspend fun failRead(request: JsonObject) {
        val error = """{"code":$TRANSIENT_ERROR,"message":"temporary read failure"}"""
        transport.respond(encodeFrame(0u, DATA, """{"jsonrpc":"2.0","id":${request.requestId()},"error":$error}"""))
    }

    suspend fun documentChanged(seq: Int) {
        val params = """{"seq":$seq,"type":"doc","data":{"name":"herdr-app","version":$seq}}"""
        sendNotice("event", params)
    }

    suspend fun removed(
        seq: Int,
        address: String,
    ) = sendNotice("event", """{"seq":$seq,"type":"removed","terminal":"$address","data":{}}""")

    suspend fun sendNotice(
        method: String,
        params: String,
    ) {
        val line = """{"jsonrpc":"2.0","method":"$method","params":$params}""" + "\n"
        transport.respond(encodeFrame(EVENT_CHANNEL, DATA, line))
        // Each credit acknowledges a frame read, so a delayed RPC can only be answered after the watcher drains it.
        transport.awaitSentFrame { it.channel == EVENT_CHANNEL && it.kind == CREDIT }
    }

    suspend fun awaitState(predicate: (LayoutWatchState) -> Boolean): LayoutWatchState {
        while (true) {
            val state = states.receiveCatching().getOrNull() ?: fail("watch completed before the expected state")
            if (predicate(state)) return state
        }
    }

    suspend fun ready(
        document: String,
        vararg addresses: String,
    ): LayoutWatchState =
        awaitState {
            it.document == LayoutWatchSource.Fresh(Json.parseToJsonElement(document)) &&
                it.terminals is LayoutWatchSource.Fresh &&
                it.terminalAddresses() == addresses.toList() &&
                it.layout != null
        }

    suspend fun assertQuiet() {
        val observed =
            withTimeoutOrNull(150) {
                select {
                    requests.onReceive { "unexpected RPC ${it.methodName()}" }
                    states.onReceiveCatching { "unexpected watch output: $it" }
                }
            }
        assertNull(observed)
    }

    fun assertReadCounts(
        lists: Int,
        documents: Int,
    ) {
        val methods =
            transport.framesSent().filter { it.channel == 0u && it.kind == DATA }.map {
                assertIs<JsonObject>(Json.parseToJsonElement(it.payload.decodeToString())).methodName()
            }
        assertEquals(1, methods.count { it == SUBSCRIBE }, methods.toString())
        assertEquals(lists, methods.count { it == LIST_TERMINALS }, methods.toString())
        assertEquals(documents, methods.count { it == GET_DOCUMENT }, methods.toString())
    }
}

private class PartialRpcWrite(
    private val delegate: ByteStreamTransport,
) : ByteStreamTransport by delegate {
    private var armed = false
    private var prefix: Byte? = null
    private val remainderEntered = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()

    fun arm() {
        armed = true
    }

    suspend fun awaitRemainder() = remainderEntered.await()

    fun release() {
        release.complete(Unit)
    }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val firstByte = prefix
        return when {
            firstByte != null -> {
                remainderEntered.complete(Unit)
                release.await()
                prefix = null
                // ScriptedTransport accepts whole frames only; forward the prefix and remainder together.
                delegate.write(byteArrayOf(firstByte) + source.copyOfRange(offset, offset + length))
                length
            }

            armed && length > 1 && source[offset] == 0.toByte() -> {
                armed = false
                prefix = source[offset]
                1
            }

            else -> {
                delegate.write(source, offset, length)
            }
        }
    }
}

private fun assertFailure(
    before: LayoutWatchSource<*>,
    after: LayoutWatchSource<*>,
) {
    val failed = assertIs<LayoutWatchSource.Failed<*>>(after)
    assertEquals(assertIs<LayoutWatchSource.Fresh<*>>(before), failed.lastKnown)
    assertEquals(TRANSIENT_ERROR, assertIs<RpcException>(failed.cause).code)
}

private fun LayoutWatchState.terminalAddresses(): List<String>? {
    val fresh = terminals as? LayoutWatchSource.Fresh ?: return null
    return fresh.value.map { it.address }
}

private fun LayoutWatchState.pane(): LayoutNode.TerminalPane? =
    layout
        ?.spaces
        ?.singleOrNull()
        ?.tabs
        ?.singleOrNull()
        ?.root as? LayoutNode.TerminalPane

private fun encodeFrame(
    channel: UInt,
    kind: UByte,
    payload: String = "",
): ByteArray = BinaryFrameCodec().encode(BinaryFrame(channel, kind, payload.encodeToByteArray()))

private fun terminal(
    address: String,
    cols: Int = 80,
    labels: String = "{}",
): String =
    """{"address":"$address","labels":$labels,"argv":["sh"],"cwd":"/tmp","state":"live","created_ms":0,""" +
        """"screen":"","cols":$cols,"rows":24}"""

private fun inventory(vararg terminals: String): String =
    """{"terminals":[${terminals.joinToString()}],"machines":[],"hidden_finished":0}"""

private fun document(
    name: String,
    pane: String? = null,
): String {
    val tabs =
        if (pane == null) {
            "[]"
        } else {
            """[{"id":"tab","root":{"id":"pane","type":"block","content":{"terminal":"$pane"}}}]"""
        }
    return """{"spaces":[{"id":"space","name":${JsonPrimitive(name)},"tabs":$tabs}]}"""
}

private fun documentResult(document: String): String = """{"value":$document,"version":1}"""
