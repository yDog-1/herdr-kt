package dev.herdr.sdk.session

import dev.herdr.sdk.protocol.BinaryFrame
import dev.herdr.sdk.protocol.BinaryFrameCodec
import dev.herdr.sdk.protocol.JsonLineCodec
import dev.herdr.sdk.transport.ByteStreamTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
                        return@ScriptedTransport plainResult(id, """{"generation":1,"framed":false}""")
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
                            plainResult(id, """{"generation":1,"framed":false}""")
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
                            plainResult(id, """{"generation":1,"framed":true}""") +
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
                        plainResult(id, """{"generation":1,"framed":true}""") +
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
    fun requestDeadlineIncludesWaitingToRegister(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    plainResult(id, """{"generation":1,"framed":false}""")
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
                            plainResult(id, """{"generation":1,"framed":false}""")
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
                    plainResult(id, """{"generation":1,"framed":false}""")
                }
            val session = HerdrSession.connect(transport)
            try {
                val unsupported = setOf("hello", "events.subscribe", "terminal.attach", "terminal.put_begin")
                val methodsBefore = transport.sentMethods.size
                unsupported.forEach { method -> assertFailsWith<SessionException> { session.call(method) } }
                assertEquals(methodsBefore, transport.sentMethods.size)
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
                        plainResult(id, """{"generation":1,"framed":false}""")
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
                        plainResult(id, """{"generation":1,"framed":false}""")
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
            val cancelStarted = CompletableDeferred<Unit>()
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    when (request.getValue("method").jsonPrimitive.content) {
                        "hello" -> {
                            plainResult(id, """{"generation":1,"framed":false}""")
                        }

                        "timeout" -> {
                            null
                        }

                        "cancel" -> {
                            cancelStarted.complete(Unit)
                            null
                        }

                        else -> {
                            plainResult(id, """{"ok":true}""")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, limits = SessionLimits(maxPendingRequests = 1))
            try {
                assertFailsWith<kotlinx.coroutines.TimeoutCancellationException> {
                    session.call("timeout", timeoutMillis = 20)
                }
                val cancelled = async { session.call("cancel") }
                cancelStarted.await()
                cancelled.cancelAndJoin()
                assertEquals(
                    "true",
                    session
                        .call("after")
                        .jsonObject
                        .getValue("ok")
                        .jsonPrimitive.content,
                )
                transport.respond(plainResult(3, """{"late":true}"""))
                assertEquals(
                    "true",
                    session
                        .call("still-open")
                        .jsonObject
                        .getValue("ok")
                        .jsonPrimitive.content,
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun disconnectDuringCallFailsTheWaiter(): Unit =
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
                        plainResult(id, """{"generation":1,"framed":false}""")
                    } else {
                        requestStarted.complete(Unit)
                        null
                    }
                }
            val session = HerdrSession.connect(transport)
            try {
                val outcome = CompletableDeferred<Result<kotlinx.serialization.json.JsonElement>>()
                val call =
                    launch {
                        outcome.complete(runCatching { session.call("pending", timeoutMillis = 5_000) })
                    }
                requestStarted.await()
                transport.cancelRead()
                val failure = withTimeout(1_000) { outcome.await() }.exceptionOrNull()
                assertTrue(failure is SessionException, "expected SessionException, got $failure")
                call.join()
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
                        plainResult(id, """{"generation":1,"framed":false}""")
                    } else {
                        plainResult(id, """{"ok":true}""")
                    }
                }
            val session = HerdrSession.connect(transport)
            transport.failNextWriteAfterOneByte()
            try {
                val failingCall = async { session.call("broken-write") }
                assertFailsWith<CancellationException> { failingCall.await() }
                assertFailsWith<SessionException> { session.call("after-broken-write") }
                withTimeout(1_000) { transport.awaitClosed() }
            } finally {
                session.close()
            }
        }
}

private fun jsonLine(message: String): ByteArray = JsonLineCodec().encode(message)

private fun plainResult(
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

private class ScriptedTransport(
    private val onRequest: suspend (JsonObject, ByteArray?) -> ByteArray?,
) : ByteStreamTransport {
    private val incoming = kotlinx.coroutines.channels.Channel<ByteArray>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    private val closeSignal = CompletableDeferred<Unit>()
    private val readAheadConsumed = CompletableDeferred<Unit>()
    private val outgoing = java.io.ByteArrayOutputStream()
    private var current = ByteArray(0)
    private var readOffset = 0
    private var failAfterFirstByte = false
    private var firstByteWritten = false
    var closed = false
        private set
    val sentFrames = mutableListOf<ByteArray>()
    val sentMethods = mutableListOf<String>()

    suspend fun respond(bytes: ByteArray) {
        incoming.send(bytes)
    }

    fun cancelRead() {
        incoming.cancel(CancellationException("scripted read cancellation"))
    }

    suspend fun awaitClosed() {
        closeSignal.await()
    }

    suspend fun closedBeforeReadAheadWasConsumed(): Boolean =
        select {
            readAheadConsumed.onAwait { false }
            closeSignal.onAwait { true }
        }

    fun failNextWriteAfterOneByte() {
        failAfterFirstByte = true
    }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (length == 0) return 0
        while (readOffset == current.size) {
            if (current.isNotEmpty()) readAheadConsumed.complete(Unit)
            current = incoming.receive()
            readOffset = 0
        }
        val count = minOf(length, current.size - readOffset)
        current.copyInto(destination, offset, readOffset, readOffset + count)
        readOffset += count
        return count
    }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        var accepted = length
        if (failAfterFirstByte && !firstByteWritten) {
            outgoing.write(source, offset, 1)
            firstByteWritten = true
            accepted = 1
        } else if (failAfterFirstByte) {
            failAfterFirstByte = false
            throw CancellationException("scripted partial write failure")
        } else {
            val message =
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
                        Json.parseToJsonElement(encoded.payload.decodeToString()).jsonObject to bytes
                    }
                }
            if (message != null) {
                sentMethods +=
                    message.first
                        .getValue("method")
                        .jsonPrimitive.content
                onRequest(message.first, message.second)?.let { incoming.send(it) }
            }
        }
        return accepted
    }

    override fun close() {
        closed = true
        closeSignal.complete(Unit)
        incoming.close()
    }
}
