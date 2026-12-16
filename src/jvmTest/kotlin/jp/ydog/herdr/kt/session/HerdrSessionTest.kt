package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.protocol.JsonLineCodec
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.getOrElse
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HerdrSessionTest {
    @Test
    fun matchesConcurrentOutOfOrderAndDuplicateResponsesByRequestId(): Unit =
        runBlocking {
            var delayed: Pair<Long, String>? = null
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    val method = request.getValue("method").jsonPrimitive.content
                    if (method == "hello") {
                        return@ScriptedTransport plainResult(id, helloResult())
                    }
                    val previous = delayed
                    if (previous == null) {
                        delayed = id to method
                        null
                    } else {
                        delayed = null
                        plainResult(id, """{"method":"$method"}""") +
                            plainResult(previous.first, """{"method":"${previous.second}"}""") +
                            plainResult(previous.first, """{"duplicate":true}""")
                    }
                }
            val session = HerdrSession.connect(transport)
            try {
                val first = async { session.call("first") }
                val second = async { session.call("second") }
                assertEquals(
                    "first",
                    first
                        .await()
                        .jsonObject
                        .getValue("method")
                        .jsonPrimitive.content,
                )
                assertEquals(
                    "second",
                    second
                        .await()
                        .jsonObject
                        .getValue("method")
                        .jsonPrimitive.content,
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun receivesPlainNotificationWithoutCompletingAnRpcCall(): Unit =
        runBlocking {
            val requestId = CompletableDeferred<Long>()
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    when (request.getValue("method").jsonPrimitive.content) {
                        "hello" -> {
                            plainResult(id, helloResult())
                        }

                        "server.status" -> {
                            requestId.complete(id)
                            jsonLine("""{"jsonrpc":"2.0","method":"event","params":{"seq":7}}""")
                        }

                        else -> {
                            error("unexpected RPC method")
                        }
                    }
                }
            val session = HerdrSession.connect(transport)
            try {
                val status = async { session.call("server.status") }
                val notification = withTimeout(1_000) { session.receiveNotification() }
                assertFalse(status.isCompleted)
                assertEquals("event", notification.getValue("method").jsonPrimitive.content)
                assertEquals(
                    "7",
                    notification
                        .getValue("params")
                        .jsonObject
                        .getValue("seq")
                        .jsonPrimitive.content,
                )
                transport.respond(plainResult(requestId.await(), """{"pid":42}"""))
                assertEquals(
                    "42",
                    status
                        .await()
                        .jsonObject
                        .getValue("pid")
                        .jsonPrimitive.content,
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun switchesAfterHelloAndProcessesBufferedFramedNotification(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    when (request.getValue("method").jsonPrimitive.content) {
                        "hello" -> {
                            plainResult(id, helloResult(framed = true)) +
                                frame("""{"jsonrpc":"2.0","method":"event","params":{"seq":1}}""")
                        }

                        else -> {
                            frame("""{"jsonrpc":"2.0","id":$id,"result":{"pid":42}}""")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val notification = withTimeout(1_000) { session.receiveNotification() }
                assertEquals("event", notification.getValue("method").jsonPrimitive.content)
                assertEquals(
                    "42",
                    session
                        .call("server.status")
                        .jsonObject
                        .getValue("pid")
                        .jsonPrimitive.content,
                )
                assertTrue(transport.sentFrames.isNotEmpty())
            } finally {
                session.close()
            }
        }

    @Test
    fun duplicateHelloIdInReadAheadDoesNotReuseTheSwitchMarker(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    if (request.getValue("method").jsonPrimitive.content == "hello") {
                        plainResult(id, helloResult(framed = true)) +
                            frame("""{"jsonrpc":"2.0","id":$id,"result":{"generation":2,"framed":true}}""")
                    } else {
                        frame("""{"jsonrpc":"2.0","id":$id,"result":{"ok":true}}""")
                    }
                }
            val dispatcher = QueuedDispatcher()
            val connecting =
                async(
                    context = dispatcher,
                    start = CoroutineStart.UNDISPATCHED,
                ) {
                    HerdrSession.connect(transport, framed = true)
                }
            try {
                val closedBeforeReadAheadWasConsumed =
                    withTimeout(1_000) { transport.closedBeforeReadAheadWasConsumed() }
                assertFalse(closedBeforeReadAheadWasConsumed)
                dispatcher.runQueued()
                val session = withTimeout(1_000) { connecting.await() }
                try {
                    assertEquals(
                        "true",
                        session
                            .call("server.status")
                            .jsonObject
                            .getValue("ok")
                            .jsonPrimitive.content,
                    )
                } finally {
                    session.close()
                }
            } finally {
                connecting.cancel()
                dispatcher.runQueued()
                transport.close()
            }
        }

    @Test
    fun scriptedWriteFailsOnlyAfterItsOwnReplyWasConsumed(): Unit =
        runBlocking {
            val helloReply = plainResult(1, helloResult())
            val targetReply = plainResult(2, """{"ok":true}""")
            val notification = jsonLine("""{"jsonrpc":"2.0","method":"event"}""")
            val peer =
                ScriptedTransport { request, _ ->
                    if (request.getValue("method").jsonPrimitive.content == "hello") helloReply else targetReply
                }
            try {
                val buffer = ByteArray(256)

                suspend fun readMessage() = buffer.copyOf(peer.read(buffer))

                peer.writeFully(jsonLine("""{"jsonrpc":"2.0","id":1,"method":"hello"}"""))
                assertContentEquals(helloReply, readMessage())
                peer.respond(notification)
                peer.failNextWriteAfterReply()
                val writing =
                    async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                        runCatching { peer.writeFully(jsonLine("""{"jsonrpc":"2.0","id":2,"method":"file.write"}""")) }
                    }
                withTimeout(1_000) {
                    assertContentEquals(notification, readMessage())
                    assertFalse(writing.isCompleted, "Write failed after reading hello, not its reply")
                    assertContentEquals(targetReply, readMessage())
                    assertFalse(writing.isCompleted, "Write failed before the reader advanced past its reply")
                    peer.respond(notification)
                    assertContentEquals(notification, readMessage())
                    assertEquals("scripted I/O after reply", writing.await().exceptionOrNull()?.message)
                }
            } finally {
                peer.close()
            }
        }

    @Test
    fun requestDeadlineIncludesWaitingToRegister(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    plainResult(id, helloResult())
                }
            val session = HerdrSession.connect(transport)
            val stateLock =
                HerdrSession::class.java
                    .getDeclaredField("stateLock")
                    .apply { isAccessible = true }
                    .get(session) as Mutex
            stateLock.lock()
            try {
                val request =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        runCatching { session.call("deadline", timeoutMillis = 30) }
                    }
                val outcome = withTimeout(500) { request.await() }
                assertTrue(outcome.exceptionOrNull() is kotlinx.coroutines.TimeoutCancellationException)
                assertEquals(listOf("hello"), transport.sentMethods)
            } finally {
                stateLock.unlock()
                session.close()
            }
        }

    @Test
    fun rejectsNonIntegerJsonNumberTokensForIdsErrorsAndGeneration(): Unit =
        runBlocking {
            val malformedMessages =
                listOf(
                    """{"jsonrpc":"2.0","id":TOKEN,"result":{}}""" to "0",
                    """{"jsonrpc":"2.0","id":TOKEN,"result":{}}""" to "+",
                    """{"jsonrpc":"2.0","id":TOKEN,"error":{"code":01,"message":"bad"}}""" to "",
                )
            malformedMessages.forEach { (template, prefix) ->
                val transport =
                    ScriptedTransport { request, _ ->
                        val id =
                            request
                                .getValue("id")
                                .jsonPrimitive.content
                                .toLong()
                        if (request.getValue("method").jsonPrimitive.content == "hello") {
                            plainResult(id, helloResult())
                        } else {
                            jsonLine(template.replace("TOKEN", "$prefix$id"))
                        }
                    }
                val session = HerdrSession.connect(transport)
                try {
                    assertFailsWith<SessionException> { session.call("malformed") }
                    withTimeout(1_000) { transport.awaitClosed() }
                } finally {
                    session.close()
                }
            }

            listOf("01", "+1").forEach { generation ->
                val transport =
                    ScriptedTransport { request, _ ->
                        val id =
                            request
                                .getValue("id")
                                .jsonPrimitive.content
                                .toLong()
                        plainResult(id, """{"generation":$generation,"framed":false}""")
                    }
                assertFailsWith<SessionException> { HerdrSession.connect(transport) }
                withTimeout(1_000) { transport.awaitClosed() }
            }
        }

    @Test
    fun rejectsConnectionStateChangingMethodsBeforeSendingThem(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    plainResult(id, helloResult())
                }
            val session = HerdrSession.connect(transport)
            try {
                val unsupported = setOf("hello")
                val methodsBefore = transport.sentMethods.size
                unsupported.forEach { method ->
                    val failure = assertFailsWith<UnsupportedRpcMethodException> { session.call(method) }
                    assertEquals(method, failure.method)
                }
                assertEquals(methodsBefore, transport.sentMethods.size)
                session.call("terminal.put_begin")
                assertEquals(methodsBefore + 1, transport.sentMethods.size)
            } finally {
                session.close()
            }
        }

    @Test
    fun reportsRpcErrorsWithoutClosingTheSession(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    if (request.getValue("method").jsonPrimitive.content == "hello") {
                        plainResult(id, helloResult())
                    } else {
                        jsonLine("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"unknown"}}""")
                    }
                }
            val session = HerdrSession.connect(transport)
            try {
                val error = assertFailsWith<RpcException> { session.call("missing") }
                assertEquals(-32601, error.code)
                assertFailsWith<RpcException> { session.call("still-missing") }
            } finally {
                session.close()
            }
        }

    @Test
    fun rejectsMalformedErrorFieldTypesAtTheRpcBoundary(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    if (request.getValue("method").jsonPrimitive.content == "hello") {
                        plainResult(id, helloResult())
                    } else {
                        jsonLine("""{"jsonrpc":"2.0","id":$id,"error":{"code":"-32601","message":"unknown"}}""")
                    }
                }
            val session = HerdrSession.connect(transport)
            try {
                assertFailsWith<SessionException> { session.call("malformed-error") }
                withTimeout(1_000) { transport.awaitClosed() }
            } finally {
                session.close()
            }
        }

    @Test
    fun rejectsUnsupportedProtocolGenerationBeforeUsingReadAheadFrames(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    plainResult(id, """{"generation":2,"framed":true}""") +
                        frame(
                            """{"jsonrpc":"2.0","method":"event","params":{}}""",
                        )
                }
            assertFailsWith<SessionException> { HerdrSession.connect(transport, framed = true) }
            assertTrue(transport.closed)
        }

    @Test
    fun timeoutAndCancellationReleaseSlotsAndLateRepliesAreIgnored(): Unit =
        runBlocking {
            val timeoutStarted = CompletableDeferred<Unit>()
            val cancelStarted = CompletableDeferred<Unit>()
            val ok = """{"ok":true}"""
            val transport =
                ScriptedTransport { request, _ ->
                    val id = request.requestId()
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(id, helloResult())
                        }

                        "timeout" -> {
                            timeoutStarted.complete(Unit)
                            null
                        }

                        "cancel" -> {
                            cancelStarted.complete(Unit)
                            null
                        }

                        else -> {
                            plainResult(id, ok)
                        }
                    }
                }
            val session = HerdrSession.connect(transport, limits = SessionLimits(maxPendingRequests = 1))
            try {
                val deadline = ManualRpcDeadline()
                val timedOut =
                    async(deadline, start = CoroutineStart.UNDISPATCHED) {
                        runCatching { session.call("timeout") }
                    }
                withTimeout(5_000) {
                    timeoutStarted.await()
                    deadline.expire()
                    val failure = assertIs<RpcOutcomeUnknownException>(timedOut.await().exceptionOrNull())
                    assertEquals("timeout", failure.method)
                }
                val cancellation = CompletableDeferred<Throwable?>()
                val cancelled =
                    async { cancellation.complete(runCatching { session.call("cancel") }.exceptionOrNull()) }
                withTimeout(5_000) {
                    cancelStarted.await()
                    cancelled.cancelAndJoin()
                    assertIs<CancellationException>(cancellation.await())
                }
                assertEquals(Json.parseToJsonElement(ok), session.call("after"))
                val (_, timeoutId, cancelId) = transport.sentIds
                transport.respond(plainResult(cancelId, """{"late":"cancelled"}"""))
                transport.respond(plainResult(timeoutId, """{"late":"timed-out"}"""))
                assertEquals(Json.parseToJsonElement(ok), session.call("still-open"))
                assertEquals(listOf("hello", "timeout", "cancel", "after", "still-open"), transport.sentMethods)
            } finally {
                session.close()
            }
        }

    @Test
    fun disconnectDuringCallReportsUnknownOutcomeAndClosesTheTransport(): Unit =
        runBlocking {
            val requestStarted = CompletableDeferred<Unit>()
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    if (request.getValue("method").jsonPrimitive.content == "hello") {
                        plainResult(id, helloResult())
                    } else {
                        requestStarted.complete(Unit)
                        null
                    }
                }
            val session = HerdrSession.connect(transport)
            try {
                val call = async { runCatching { session.call("doc.set") } }
                withTimeout(5_000) {
                    requestStarted.await()
                    transport.endRead()
                    val failure = assertIs<RpcOutcomeUnknownException>(call.await().exceptionOrNull())
                    assertEquals("doc.set", failure.method)
                    transport.awaitClosed()
                }
                assertEquals(listOf("hello", "doc.set"), transport.sentMethods)
            } finally {
                session.close()
            }
        }

    @Test
    fun aPartialWriteFailureClosesTheConnection(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    if (request.getValue("method").jsonPrimitive.content == "hello") {
                        plainResult(id, helloResult())
                    } else {
                        plainResult(id, """{"ok":true}""")
                    }
                }
            val session = HerdrSession.connect(transport)
            transport.failNextWriteAfterOneByte()
            try {
                val failure = assertFailsWith<RpcOutcomeUnknownException> { session.call("broken-write") }
                assertEquals("broken-write", failure.method)
                assertFailsWith<SessionException> { session.call("after-broken-write") }
                withTimeout(1_000) { transport.awaitClosed() }
            } finally {
                session.close()
            }
        }
}

internal fun jsonLine(message: String): ByteArray = JsonLineCodec().encode(message)

internal fun plainResult(
    id: Long,
    result: String,
): ByteArray = jsonLine("""{"jsonrpc":"2.0","id":$id,"result":$result}""")

private fun frame(message: String): ByteArray =
    BinaryFrameCodec().encode(
        BinaryFrame(0u, 0u, message.encodeToByteArray()),
    )

private class QueuedDispatcher : CoroutineDispatcher() {
    private val queued = ArrayDeque<Runnable>()

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        synchronized(queued) { queued.addLast(block) }
    }

    fun runQueued() {
        while (true) {
            val next = synchronized(queued) { queued.removeFirstOrNull() } ?: return
            next.run()
        }
    }
}

internal class ScriptedTransport(
    private val onRequest: suspend (JsonObject, ByteArray?) -> ByteArray?,
) : ByteStreamTransport {
    private class IncomingChunk(
        val bytes: ByteArray,
        val consumed: CompletableDeferred<Unit>? = null,
    )

    private val incoming = Channel<IncomingChunk>(Channel.UNLIMITED)
    private val closeSignal = CompletableDeferred<Unit>()
    private val helloReplyConsumed = CompletableDeferred<Unit>()
    private val outgoing = java.io.ByteArrayOutputStream()
    private var current = IncomingChunk(ByteArray(0))
    private var readOffset = 0
    private var failAfterFirstByte = false
    private var firstByteWritten = false
    private var holdWrite = false
    private var failHeldWriteOnCancellation = false
    private var failAfterReply: (suspend () -> Nothing)? = null
    private var closeFailures = 0
    private var closeFailure: Throwable? = null
    private val writeHeld = CompletableDeferred<Unit>()
    private val releaseWrite = CompletableDeferred<Unit>()
    var closed = false
        private set
    var closeAttempts = 0
        private set
    val sentFrames = mutableListOf<ByteArray>()
    val sentMethods = mutableListOf<String>()
    val sentIds = mutableListOf<Long>()
    private val sentFrameSignal = Channel<BinaryFrame>(Channel.UNLIMITED)

    suspend fun awaitSentFrame(matching: (BinaryFrame) -> Boolean = { true }): BinaryFrame {
        while (true) {
            val frame = sentFrameSignal.receive()
            if (matching(frame)) return frame
        }
    }

    /** Every framed message written so far, decoded in wire order, without consuming the signal. */
    fun framesSent(): List<BinaryFrame> =
        synchronized(outgoing) {
            sentFrames.map { BinaryFrameCodec().feed(it).single() }
        }

    suspend fun respond(bytes: ByteArray) {
        incoming.send(IncomingChunk(bytes))
    }

    fun cancelRead() {
        incoming.cancel(CancellationException("scripted read cancellation"))
    }

    fun endRead() {
        incoming.close()
    }

    fun failRead(cause: Throwable) {
        incoming.close(cause)
    }

    suspend fun awaitClosed() {
        closeSignal.await()
    }

    suspend fun closedBeforeReadAheadWasConsumed(): Boolean =
        select {
            helloReplyConsumed.onAwait { false }
            closeSignal.onAwait { true }
        }

    fun failNextWriteAfterOneByte() {
        failAfterFirstByte = true
    }

    fun holdNextWrite() {
        holdWrite = true
    }

    fun failHeldWriteWhenCancelled() {
        holdWrite = true
        failHeldWriteOnCancellation = true
    }

    suspend fun awaitWriteHeld() {
        writeHeld.await()
    }

    fun releaseHeldWrite() {
        releaseWrite.complete(Unit)
    }

    fun failNextWriteAfterReply(fail: suspend () -> Nothing = { throw IOException("scripted I/O after reply") }) {
        failAfterReply = fail
    }

    fun failNextClose() {
        closeFailures += 1
    }

    fun failNextCloseWith(error: Throwable) {
        closeFailure = error
    }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        return if (length == 0) {
            0
        } else {
            while (readOffset == current.bytes.size) {
                current.consumed?.complete(Unit)
                current =
                    incoming.receiveCatching().getOrElse { failure ->
                        if (failure != null) throw failure
                        return -1
                    }
                readOffset = 0
            }
            val count = minOf(length, current.bytes.size - readOffset)
            current.bytes.copyInto(destination, offset, readOffset, readOffset + count)
            readOffset += count
            count
        }
    }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        waitForHeldWrite()
        if (failAfterFirstByte) return writeWithPartialFailure(source, offset, length)
        takeOutgoingMessage(source, offset, length)?.let { routeMessage(it) }
        return length
    }

    private suspend fun waitForHeldWrite() {
        if (!holdWrite) return
        holdWrite = false
        writeHeld.complete(Unit)
        try {
            releaseWrite.await()
        } catch (error: CancellationException) {
            if (failHeldWriteOnCancellation) throw java.io.IOException("scripted I/O failure")
            throw error
        }
    }

    private fun writeWithPartialFailure(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (!firstByteWritten) {
            outgoing.write(source, offset, 1)
            firstByteWritten = true
            return 1
        }
        failAfterFirstByte = false
        throw CancellationException("scripted partial write failure")
    }

    private fun takeOutgoingMessage(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Pair<JsonObject, ByteArray?>? =
        synchronized(outgoing) {
            outgoing.write(source, offset, length)
            val bytes = outgoing.toByteArray()
            if (bytes.firstOrNull() == '{'.code.toByte()) {
                val lineEnd = bytes.indexOf('\n'.code.toByte())
                if (lineEnd < 0) {
                    null
                } else {
                    outgoing.reset()
                    Json.parseToJsonElement(bytes.copyOfRange(0, lineEnd).decodeToString()).jsonObject to null
                }
            } else {
                outgoing.reset()
                sentFrames += bytes
                val encoded = BinaryFrameCodec().feed(bytes).single()
                sentFrameSignal.trySend(encoded)
                if (encoded.channel != 0u || encoded.kind != 0u.toUByte() || encoded.payload.isEmpty()) {
                    null
                } else {
                    Json.parseToJsonElement(encoded.payload.decodeToString()).jsonObject to bytes
                }
            }
        }

    private suspend fun routeMessage(message: Pair<JsonObject, ByteArray?>) {
        val method =
            message.first
                .getValue("method")
                .jsonPrimitive.content
        sentMethods += method
        sentIds +=
            message.first
                .getValue("id")
                .jsonPrimitive.content
                .toLong()
        val response = onRequest(message.first, message.second) ?: return
        val fail = failAfterReply
        if (fail != null) {
            failAfterReply = null
            val consumed = CompletableDeferred<Unit>()
            incoming.send(IncomingChunk(response, consumed))
            consumed.await()
            fail()
        }
        incoming.send(IncomingChunk(response, helloReplyConsumed.takeIf { method == "hello" }))
    }

    override fun close() {
        closeAttempts += 1
        closeFailure?.let {
            closeFailure = null
            throw it
        }
        if (closeFailures > 0) {
            closeFailures -= 1
            throw IllegalStateException("scripted close failure")
        }
        closed = true
        closeSignal.complete(Unit)
        incoming.close()
    }
}
