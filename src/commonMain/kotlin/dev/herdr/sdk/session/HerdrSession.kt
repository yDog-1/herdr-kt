package dev.herdr.sdk.session

import dev.herdr.sdk.protocol.BinaryFrame
import dev.herdr.sdk.protocol.BinaryFrameCodec
import dev.herdr.sdk.protocol.BinaryFrameLimits
import dev.herdr.sdk.protocol.JsonLineCodec
import dev.herdr.sdk.protocol.JsonLineLimits
import dev.herdr.sdk.transport.ByteStreamTransport
import dev.herdr.sdk.transport.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private const val MAX_PENDING_REQUESTS = 4096
private val JSON_INTEGER = Regex("-?(0|[1-9][0-9]*)")
private val SESSION_MANAGED_METHODS =
    setOf(
        "hello",
        "events.subscribe",
        "terminal.attach",
        "terminal.put_begin",
        "terminal.put_chunk",
        "terminal.put_finish",
        "terminal.put_abort",
    )

/** Resource limits for a single RPC session. */
public data class SessionLimits(
    public val jsonLine: JsonLineLimits = JsonLineLimits(),
    public val frame: BinaryFrameLimits = BinaryFrameLimits(),
    public val maxPendingRequests: Int = 256,
    public val requestTimeoutMillis: Long = 30_000,
) {
    init {
        require(maxPendingRequests in 1..MAX_PENDING_REQUESTS)
        require(requestTimeoutMillis > 0)
    }
}

/** A JSON-RPC error returned by Core. */
public class RpcException(
    public val code: Int,
    override val message: String,
    public val data: JsonElement?,
) : Exception(message)

/** A request, framing, or connection failure in a session. */
public class SessionException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** Owns one byte stream and routes its plain or framed channel-0 JSON-RPC replies. */
@Suppress("TooManyFunctions")
public class HerdrSession private constructor(
    private val transport: ByteStreamTransport,
    private val limits: SessionLimits,
) {
    private enum class Phase { PLAIN, FRAMED, CLOSED }

    private sealed interface IncomingMessage {
        data class Notification(
            val envelope: JsonObject,
        ) : IncomingMessage

        data class Response(
            val id: Long,
            val result: JsonElement?,
            val error: RpcError?,
        ) : IncomingMessage
    }

    private data class RpcError(
        val code: Int,
        val message: String,
        val data: JsonElement?,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateLock = Mutex()
    private val writeLock = Mutex()
    private val pending = mutableMapOf<Long, CompletableDeferred<JsonElement>>()
    private val notifications = Channel<JsonObject>(capacity = MAX_QUEUED_NOTIFICATIONS)
    private var nextId = 1L
    private var phase = Phase.PLAIN
    private var switchAfterId: Long? = null
    private var terminalCause: Throwable? = null

    /** Pinned hello result, including advertised methods and capabilities. */
    public lateinit var hello: JsonObject
        private set
    private val plainCodec = JsonLineCodec(limits.jsonLine)
    private val frameCodec = BinaryFrameCodec(limits.frame)
    private val reader: Job = scope.launch { receiveLoop() }

    /** Calls `hello` and settles the wire mode before returning the result. */
    internal suspend fun connectHello(framed: Boolean = false): JsonElement {
        val result =
            callInternal(
                "hello",
                buildJsonObject { put("framed", framed) },
                limits.requestTimeoutMillis,
                framed,
            )
        hello = parseHello(result, framed)
        return hello
    }

    /** Sends one request and returns its JSON result. Errors remain correlated to this request. */
    public suspend fun call(
        method: String,
        params: JsonObject = JsonObject(emptyMap()),
        timeoutMillis: Long = limits.requestTimeoutMillis,
    ): JsonElement {
        require(method.isNotBlank())
        require(timeoutMillis > 0)
        if (method in SESSION_MANAGED_METHODS) {
            sessionFailure("$method requires connection or channel management that this session does not provide")
        }
        return callInternal(method, params, timeoutMillis, switchToFramed = false)
    }

    /** Waits for the next server notification. Queue overflow fails the session rather than dropping messages. */
    public suspend fun receiveNotification(): JsonObject = notifications.receive()

    /** Closes the session and completes outstanding calls without retrying them. */
    public suspend fun close() {
        val cause = SessionException("Session closed by caller")
        val shouldClose = stateLock.withLock { closeState(cause) }
        if (shouldClose) {
            try {
                transport.close()
            } finally {
                scope.cancel()
            }
        }
        reader.join()
    }

    private suspend fun callInternal(
        method: String,
        params: JsonObject,
        timeoutMillis: Long,
        switchToFramed: Boolean,
    ): JsonElement {
        var registeredId: Long? = null
        try {
            return withTimeout(timeoutMillis) {
                val (id, response) = registerRequest(switchToFramed)
                registeredId = id
                writeRequest(id, method, params)
                response.await()
            }
        } finally {
            registeredId?.let { id ->
                withContext(NonCancellable) {
                    stateLock.withLock {
                        pending.remove(id)
                        if (switchAfterId == id) switchAfterId = null
                    }
                }
            }
        }
    }

    private suspend fun registerRequest(switchToFramed: Boolean): Pair<Long, CompletableDeferred<JsonElement>> =
        stateLock.withLock {
            ensureOpen()
            if (pending.size >= limits.maxPendingRequests) sessionFailure("Pending RPC limit reached")
            if (switchToFramed && phase != Phase.PLAIN) sessionFailure("Session is not in plain mode")
            if (nextId == Long.MAX_VALUE) sessionFailure("RPC request ID space exhausted")
            val id = nextId++
            val response = CompletableDeferred<JsonElement>()
            pending[id] = response
            if (switchToFramed) switchAfterId = id
            id to response
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun writeRequest(
        id: Long,
        method: String,
        params: JsonObject,
    ) {
        val request =
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            }.toString()
        writeLock.withLock {
            val writePhase =
                stateLock.withLock {
                    ensureOpen()
                    phase
                }
            val bytes =
                when (writePhase) {
                    Phase.PLAIN -> plainCodec.encode(request)
                    Phase.FRAMED -> frameCodec.encode(BinaryFrame(0u, 0u, request.encodeToByteArray()))
                    Phase.CLOSED -> throwClosed()
                }
            stateLock.withLock {
                ensureOpen()
                if (phase != writePhase) sessionFailure("Session mode changed while preparing a request")
            }
            try {
                transport.writeFully(bytes)
            } catch (error: Exception) {
                withContext(NonCancellable) { terminate(SessionException("Request write failed", error)) }
                throw error
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun receiveLoop() {
        val buffer = ByteArray(RECEIVE_BUFFER_BYTES)
        try {
            while (true) {
                val read = transport.read(buffer)
                if (read <= 0 || read > buffer.size) {
                    sessionFailure("Connection ended or transport returned an invalid read count")
                }
                consumeBytes(buffer, read)
            }
        } catch (error: Exception) {
            withContext(NonCancellable) {
                val isOpen = stateLock.withLock { phase != Phase.CLOSED }
                if (isOpen) terminate(error)
            }
        }
    }

    private suspend fun consumeBytes(
        bytes: ByteArray,
        length: Int,
    ) {
        var offset = 0
        while (offset < length) {
            offset +=
                when (stateLock.withLock { phase }) {
                    Phase.PLAIN -> consumePlain(bytes, offset, length - offset)
                    Phase.FRAMED -> consumeFrames(bytes, offset, length - offset)
                    Phase.CLOSED -> return
                }
        }
    }

    private suspend fun consumePlain(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val parsed = plainCodec.feed(bytes, offset, length)
        parsed.message?.let { processMessage(it) }
        return parsed.bytesConsumed
    }

    private suspend fun consumeFrames(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        frameCodec.feed(bytes, offset, length).forEach { frame ->
            if (frame.channel == RPC_CHANNEL && frame.kind == DATA_KIND) {
                processMessage(frame.payload.decodeToString(throwOnInvalidSequence = true))
            }
        }
        return length
    }

    private suspend fun processMessage(text: String) {
        when (val message = parseMessage(text)) {
            is IncomingMessage.Notification -> {
                if (notifications.trySend(message.envelope).isFailure) sessionFailure("Core notification queue is full")
            }

            is IncomingMessage.Response -> {
                deliverResponse(message)
            }
        }
    }

    private suspend fun parseMessage(text: String): IncomingMessage {
        val envelope =
            try {
                Json.parseToJsonElement(text).jsonObject
            } catch (error: kotlinx.serialization.SerializationException) {
                throw SessionException("Core sent an invalid JSON-RPC message", error)
            }
        if (envelope["jsonrpc"] != JSON_RPC_VERSION) sessionFailure("Core message is not JSON-RPC 2.0")
        val id = envelope["id"] ?: return parseNotification(envelope)
        if ("method" in envelope || "params" in envelope) sessionFailure("Core response contains request fields")
        val primitive = id as? JsonPrimitive ?: sessionFailure("Core response has an invalid request ID")
        val requestId = primitive.integerValue("Core response has an invalid request ID") { it.toLongOrNull() }
        val hasError = "error" in envelope
        val hasResult = "result" in envelope
        if (hasError == hasResult) sessionFailure("Core response must contain exactly one of result or error")
        val error = if (hasError) parseError(envelope) else null
        return IncomingMessage.Response(requestId, envelope["result"], error)
    }

    private fun parseNotification(envelope: JsonObject): IncomingMessage.Notification {
        val method = envelope["method"] as? JsonPrimitive
        if (method == null || !method.isString || method.content.isBlank()) {
            sessionFailure("Core notification has no string method")
        }
        if ("result" in envelope || "error" in envelope) sessionFailure("Core notification contains response fields")
        val params = envelope["params"]
        if (params != null && params !is JsonObject && params !is JsonArray) {
            sessionFailure("Core notification params must be an object or array")
        }
        return IncomingMessage.Notification(envelope)
    }

    private fun parseError(envelope: JsonObject): RpcError {
        val error = envelope["error"] as? JsonObject ?: sessionFailure("Core error is not an object")
        val codeValue = error["code"] as? JsonPrimitive
        if (codeValue == null) sessionFailure("Core returned an error without an integer code")
        val code = codeValue.integerValue("Core returned an error without an integer code") { it.toIntOrNull() }
        val messageValue = error["message"] as? JsonPrimitive
        if (messageValue == null || !messageValue.isString) {
            sessionFailure("Core returned an error without a string message")
        }
        val message = messageValue.content
        return RpcError(code, message, error["data"])
    }

    private suspend fun deliverResponse(response: IncomingMessage.Response) {
        val isSwitchResponse = stateLock.withLock { response.id == switchAfterId }
        val waiter =
            if (isSwitchResponse) {
                writeLock.withLock {
                    stateLock.withLock {
                        if (phase == Phase.CLOSED) {
                            null
                        } else {
                            if (response.id == switchAfterId) {
                                switchAfterId = null
                                if (response.error == null) {
                                    hello = parseHello(response.result, framed = true)
                                    phase = Phase.FRAMED
                                }
                            }
                            pending[response.id]
                        }
                    }
                }
            } else {
                stateLock.withLock {
                    if (phase == Phase.CLOSED) null else pending[response.id]
                }
            } ?: return
        val rpcError = response.error
        if (rpcError != null) {
            waiter.completeExceptionally(RpcException(rpcError.code, rpcError.message, rpcError.data))
        } else {
            waiter.complete(checkNotNull(response.result))
        }
    }

    private suspend fun terminate(error: Exception) {
        val cause = if (error is SessionException) error else SessionException("Session connection failed", error)
        val shouldClose = stateLock.withLock { closeState(cause) }
        if (!shouldClose) return
        try {
            transport.close()
        } finally {
            scope.cancel()
        }
    }

    private fun closeState(cause: Throwable): Boolean {
        if (phase == Phase.CLOSED) return false
        phase = Phase.CLOSED
        terminalCause = cause
        pending.values.forEach { it.completeExceptionally(cause) }
        pending.clear()
        notifications.close(cause)
        return true
    }

    private fun parseHello(
        result: JsonElement?,
        framed: Boolean,
    ): JsonObject {
        val value = result as? JsonObject ?: failHandshake("hello result is not an object")
        val actualFramed = value["framed"] as? JsonPrimitive
        if (actualFramed == null || actualFramed.isString || actualFramed.content != framed.toString()) {
            failHandshake("Core did not confirm the requested framed mode")
        }
        val generation = value["generation"] as? JsonPrimitive
        if (
            generation == null ||
            generation.integerValue("Core reported an unsupported protocol generation") { it.toIntOrNull() } !=
            SUPPORTED_GENERATION
        ) {
            failHandshake("Core reported an unsupported protocol generation")
        }
        return value
    }

    private fun ensureOpen() {
        if (phase == Phase.CLOSED) throwClosed()
    }

    private fun throwClosed(): Nothing = throw SessionException("Session is closed", terminalCause)

    private fun failHandshake(message: String): Nothing = sessionFailure(message)

    private fun <T> JsonPrimitive.integerValue(
        message: String,
        parse: (String) -> T?,
    ): T =
        if (isString || !JSON_INTEGER.matches(content)) {
            sessionFailure(message)
        } else {
            parse(content) ?: sessionFailure(message)
        }

    private fun sessionFailure(message: String): Nothing = throw SessionException(message)

    public companion object {
        private const val MAX_QUEUED_NOTIFICATIONS = 64
        private const val SUPPORTED_GENERATION = 1
        private const val RECEIVE_BUFFER_BYTES = 8192
        private const val RPC_CHANNEL = 0u
        private val DATA_KIND = 0u.toUByte()
        private val JSON_RPC_VERSION = JsonPrimitive("2.0")

        /** Opens a session and performs the mandatory hello negotiation. */
        public suspend fun connect(
            transport: ByteStreamTransport,
            framed: Boolean = false,
            limits: SessionLimits = SessionLimits(),
        ): HerdrSession {
            val session = HerdrSession(transport, limits)
            var connected = false
            try {
                session.connectHello(framed)
                connected = true
                return session
            } finally {
                if (!connected) withContext(NonCancellable) { session.close() }
            }
        }
    }
}
