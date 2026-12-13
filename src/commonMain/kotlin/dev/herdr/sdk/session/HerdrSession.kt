package dev.herdr.sdk.session

import dev.herdr.sdk.protocol.BinaryFrame
import dev.herdr.sdk.protocol.BinaryFrameCodec
import dev.herdr.sdk.protocol.BinaryFrameLimits
import dev.herdr.sdk.protocol.JsonLineCodec
import dev.herdr.sdk.protocol.JsonLineLimits
import dev.herdr.sdk.rpc.generated.HelloRpc
import dev.herdr.sdk.rpc.generated.UnsupportedRpcMethods
import dev.herdr.sdk.transport.ByteStreamTransport
import dev.herdr.sdk.transport.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val MAX_PENDING_REQUESTS = 4096
private val JSON_INTEGER = Regex("-?(0|[1-9][0-9]*)")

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
public open class SessionException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** A pinned method whose direct call this session refuses before anything is sent. */
public class UnsupportedRpcMethodException(
    public val method: String,
    message: String,
) : SessionException(message)

/** The request may have reached Core, but no correlated response confirmed its outcome. */
public class RpcOutcomeUnknownException(
    public val method: String,
    cause: Throwable,
) : SessionException("The outcome of RPC '$method' is unknown; do not retry it blindly", cause)

/** Owns one byte stream and routes its plain or framed channel-0 JSON-RPC replies. */
@Suppress("TooManyFunctions")
public class HerdrSession private constructor(
    private val transport: ByteStreamTransport,
    private val limits: SessionLimits,
) {
    private enum class Phase { PLAIN, FRAMED, CLOSED }

    private class PendingRequest(
        val deadline: TimeMark,
    ) {
        val response = CompletableDeferred<RoutedResponse>()
        var routedResponse: RoutedResponse? = null
    }

    private class RequestWrite(
        private val deadline: TimeMark,
    ) {
        var started = false
            private set

        suspend fun start() {
            currentCoroutineContext().ensureActive()
            if (deadline.hasPassedNow()) withTimeout(0) { Unit }
            started = true
        }
    }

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

    private data class RoutedResponse(
        val result: JsonElement?,
        val error: RpcError?,
        val routedBeforeDeadline: Boolean,
    ) {
        fun resultOrThrow(): JsonElement {
            val rpcError = error
            if (rpcError != null) throw RpcException(rpcError.code, rpcError.message, rpcError.data)
            return checkNotNull(result)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateLock = Mutex()
    private val writeLock = Mutex()
    private val transportCloseLock = Mutex()
    private val pending = mutableMapOf<Long, PendingRequest>()
    private val notifications = Channel<JsonObject>(capacity = MAX_QUEUED_NOTIFICATIONS)
    private var nextId = 1L
    private var phase = Phase.PLAIN
    private var switchAfterId: Long? = null
    private var terminalCause: Throwable? = null
    private var connectionEstablished = false
    private var transportClosed = false
    private val transportCloseFailures = mutableListOf<Throwable>()

    /**
     * Pinned hello result, including advertised methods and capabilities. Every handshake validates
     * it against the typed contract; read it typed through [HelloRpc.result].
     */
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
        adoptHello(result, framed)
        return hello
    }

    /** A pre-write timeout remains a timeout; post-write timeout or connection failure may have unknown outcome. */
    public suspend fun call(
        method: String,
        params: JsonObject = JsonObject(emptyMap()),
        timeoutMillis: Long = limits.requestTimeoutMillis,
    ): JsonElement {
        val deadline = TimeSource.Monotonic.markNow() + timeoutMillis.milliseconds
        require(method.isNotBlank())
        require(timeoutMillis > 0)
        UnsupportedRpcMethods.reasons[method]?.let { reason ->
            throw UnsupportedRpcMethodException(method, "$method is not callable directly: $reason")
        }
        return callInternal(method, params, timeoutMillis, switchToFramed = false, deadline = deadline)
    }

    /** Waits for the next server notification. Queue overflow fails the session rather than dropping messages. */
    public suspend fun receiveNotification(): JsonObject = notifications.receive()

    /** Closes the session, completes pending calls, and reports transport shutdown failure. */
    public suspend fun close() {
        withContext(NonCancellable) {
            val cause = SessionException("Session closed by caller")
            stateLock.withLock { closeState(cause) }
            try {
                transportCloseLock.withLock { closeTransportLocked() }
            } finally {
                scope.cancel()
            }
            reader.join()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun callInternal(
        method: String,
        params: JsonObject,
        timeoutMillis: Long,
        switchToFramed: Boolean,
        deadline: TimeMark = TimeSource.Monotonic.markNow() + timeoutMillis.milliseconds,
    ): JsonElement {
        val callerJob = currentCoroutineContext()[Job]
        val requestWrite = RequestWrite(deadline)
        var registeredRequest: Pair<Long, PendingRequest>? = null
        var routedResponse: RoutedResponse? = null
        val outcome =
            try {
                Result.success(
                    withTimeout(timeoutMillis) {
                        val request = registerRequest(switchToFramed, deadline)
                        registeredRequest = request
                        val (id, pendingRequest) = request
                        writeRequest(id, method, params, requestWrite)
                        val response = pendingRequest.response.await()
                        if (!response.routedBeforeDeadline) withTimeout(0) { Unit }
                        response.resultOrThrow()
                    },
                )
            } catch (error: Throwable) {
                Result.failure(error)
            } finally {
                registeredRequest?.let { (id, request) ->
                    withContext(NonCancellable) {
                        stateLock.withLock {
                            routedResponse = request.routedResponse
                            pending.remove(id)
                            if (switchAfterId == id) switchAfterId = null
                        }
                    }
                }
            }
        try {
            callerJob?.ensureActive()
        } catch (cancelled: CancellationException) {
            outcome.exceptionOrNull()?.let { cancelled.suppressDistinct(it) }
            throw cancelled
        }
        return outcome.getOrElse { error ->
            val reply = routedResponse
            val canRecoverReply = error is TimeoutCancellationException || error is SessionException
            if (canRecoverReply && requestWrite.started && reply?.routedBeforeDeadline == true) {
                return reply.resultOrThrow()
            }
            throw when (error) {
                is CancellationException, is SessionException -> outcomeFailure(method, error, requestWrite.started)
                else -> error
            }
        }
    }

    private suspend fun registerRequest(
        switchToFramed: Boolean,
        deadline: TimeMark,
    ): Pair<Long, PendingRequest> =
        stateLock.withLock {
            ensureOpen()
            if (pending.size >= limits.maxPendingRequests) sessionFailure("Pending RPC limit reached")
            if (switchToFramed && phase != Phase.PLAIN) sessionFailure("Session is not in plain mode")
            if (nextId == Long.MAX_VALUE) sessionFailure("RPC request ID space exhausted")
            val id = nextId++
            val response = PendingRequest(deadline)
            pending[id] = response
            if (switchToFramed) switchAfterId = id
            id to response
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun writeRequest(
        id: Long,
        method: String,
        params: JsonObject,
        requestWrite: RequestWrite,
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
            requestWrite.start()
            try {
                transport.writeFully(bytes)
            } catch (error: Exception) {
                val failure = error as? SessionException ?: SessionException("Request write failed", error)
                withContext(NonCancellable) { terminate(failure) }
                throw failure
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
        val routedResponse =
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
                            pending[response.id]?.let { request ->
                                val routed =
                                    request.routedResponse
                                        ?: RoutedResponse(
                                            response.result,
                                            response.error,
                                            !request.deadline.hasPassedNow(),
                                        )
                                request.routedResponse = routed
                                request to routed
                            }
                        }
                    }
                }
            } else {
                stateLock.withLock {
                    if (phase == Phase.CLOSED) {
                        null
                    } else {
                        pending[response.id]?.let { request ->
                            val routed =
                                request.routedResponse
                                    ?: RoutedResponse(
                                        response.result,
                                        response.error,
                                        !request.deadline.hasPassedNow(),
                                    )
                            request.routedResponse = routed
                            request to routed
                        }
                    }
                }
            } ?: return
        val (waiter, reply) = routedResponse
        waiter.response.complete(reply)
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun closeAfterFailedConnect(failure: Throwable): Nothing {
        withContext(NonCancellable) {
            stateLock.withLock { closeState(failure) }
            val shutdownSucceeded =
                try {
                    transportCloseLock.withLock {
                        try {
                            closeTransportLocked()
                            true
                        } catch (_: Throwable) {
                            false
                        } finally {
                            transportCloseFailures.forEach { failure.suppressDistinct(it) }
                        }
                    }
                } finally {
                    scope.cancel()
                }
            if (shutdownSucceeded) reader.join()
        }
        throw failure
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun terminate(error: Exception) {
        val cause = if (error is SessionException) error else SessionException("Session connection failed", error)
        transportCloseLock.withLock {
            val established =
                stateLock.withLock {
                    if (!closeState(cause)) return
                    connectionEstablished
                }
            try {
                closeTransportLocked()
            } catch (cleanupFailure: Throwable) {
                cause.suppressDistinct(cleanupFailure)
                if (established && cleanupFailure is Error) throw cleanupFailure
            } finally {
                scope.cancel()
            }
        }
    }

    private fun Throwable.suppressDistinct(failure: Throwable) {
        if (!containsThrowable(this, failure) && !containsThrowable(failure, this)) {
            addSuppressed(failure)
        }
    }

    private fun containsThrowable(
        root: Throwable,
        target: Throwable,
    ): Boolean {
        val visited = mutableSetOf<Throwable>()
        val pending = mutableListOf(root)
        while (pending.isNotEmpty()) {
            val current = pending.removeAt(pending.lastIndex)
            if (current === target) return true
            if (visited.add(current)) {
                current.cause?.let(pending::add)
                current.suppressed.forEach(pending::add)
            }
        }
        return false
    }

    @Suppress("TooGenericExceptionCaught")
    private fun closeTransportLocked() {
        if (transportClosed) return
        try {
            transport.close()
            transportClosed = true
        } catch (failure: Throwable) {
            transportCloseFailures += failure
            throw failure
        }
    }

    private fun closeState(cause: Throwable): Boolean {
        if (phase == Phase.CLOSED) return false
        phase = Phase.CLOSED
        terminalCause = cause
        pending.values.forEach { it.response.completeExceptionally(cause) }
        pending.clear()
        notifications.close(cause)
        return true
    }

    private fun adoptHello(
        result: JsonElement?,
        framed: Boolean,
    ) {
        val parsed = parseHello(result, framed)
        try {
            HelloRpc.decode(parsed)
        } catch (failure: IllegalArgumentException) {
            failHandshake("hello result does not match the pinned contract: ${failure.message}")
        }
        hello = parsed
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

    private fun outcomeFailure(
        method: String,
        error: Exception,
        requestMayHaveBeenSent: Boolean,
    ): Exception =
        if (!requestMayHaveBeenSent || error is RpcOutcomeUnknownException) {
            error
        } else {
            RpcOutcomeUnknownException(method, error)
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
        @Suppress("TooGenericExceptionCaught")
        public suspend fun connect(
            transport: ByteStreamTransport,
            framed: Boolean = false,
            limits: SessionLimits = SessionLimits(),
        ): HerdrSession {
            val session = HerdrSession(transport, limits)
            try {
                session.connectHello(framed)
                session.stateLock.withLock {
                    session.ensureOpen()
                    session.connectionEstablished = true
                }
                return session
            } catch (failure: Throwable) {
                session.closeAfterFailedConnect(failure)
            }
        }
    }
}
