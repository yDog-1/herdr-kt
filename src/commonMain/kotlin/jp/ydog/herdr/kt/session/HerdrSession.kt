package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.protocol.BinaryFrameLimits
import jp.ydog.herdr.kt.protocol.JsonLineCodec
import jp.ydog.herdr.kt.protocol.JsonLineLimits
import jp.ydog.herdr.kt.rpc.generated.UnsupportedRpcMethods
import jp.ydog.herdr.kt.rpc.generated.decodeHelloResult
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.writeFully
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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val MAX_PENDING_REQUESTS = 4096
private val JSON_INTEGER = Regex("-?(0|[1-9][0-9]*)")
private const val BITS_PER_BYTE: Int = 8

/**
 * Resource limits for a single RPC session.
 *
 * [jsonLine] and [frame] bound incoming protocol messages. [maxPendingRequests] bounds concurrent RPCs.
 * [requestTimeoutMillis] is the deadline for a request. Invalid limits throw [IllegalArgumentException].
 */
public data class SessionLimits(
    public val jsonLine: JsonLineLimits = JsonLineLimits(),
    public val frame: BinaryFrameLimits = BinaryFrameLimits(),
    public val maxPendingRequests: Int = 256,
    public val requestTimeoutMillis: Long = 30_000,
    /**
     * Notifications this session buffers for a caller that has not read them yet, accepted from 1 to
     * 65536 and defaulting to 64. A plain `events.subscribe` reads through that queue, so a caller
     * that falls this far behind ends its subscription instead of losing events silently, and
     * resynchronizes by reconnecting. This bound only decides how much this SDK buffers. Core's own
     * plain backlog is separate and its `missed` notification arrives when Core falls behind, which
     * this setting neither causes nor prevents.
     */
    public val maxQueuedNotifications: Int = DEFAULT_QUEUED_NOTIFICATIONS,
    /** Bytes a channel stream buffers for a caller that is not reading; one frame is always accepted. */
    public val maxBufferedStreamBytes: Int = CORE_STREAM_BACKLOG_BYTES,
) {
    init {
        require(maxPendingRequests in 1..MAX_PENDING_REQUESTS)
        require(requestTimeoutMillis > 0)
        require(maxBufferedStreamBytes in 1..MAX_BUFFERED_STREAM_BYTES)
        require(maxQueuedNotifications in 1..MAX_QUEUED_NOTIFICATIONS)
    }

    public companion object {
        /** Core's own slow-consumer backlog threshold, from the pinned wire specification. */
        public const val CORE_STREAM_BACKLOG_BYTES: Int = 4 * 1024 * 1024

        /** Notifications a session buffers by default for a caller that has not read them yet. */
        public const val DEFAULT_QUEUED_NOTIFICATIONS: Int = 64
        private const val MAX_QUEUED_NOTIFICATIONS: Int = 65_536
        private const val MAX_BUFFERED_STREAM_BYTES: Int = 64 * 1024 * 1024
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

/**
 * A plain-mode connection became notification-only, so this operation is unavailable on it.
 *
 * The pinned contract says a plain connection that carried `events.subscribe` "then carries only
 * notifications": Core reads and discards later request lines, so a call sent now would hang until
 * its timeout and report an unknown outcome even though Core never ran it. Open a framed session
 * for calls, and close the session to end its subscription, because plain mode has no unsubscribe.
 * A call already written when the subscribe reply arrives is failed with this type at once, because
 * Core reads plain lines one at a time and that call cannot be answered either.
 */
public class PlainSubscriptionOwnsConnectionException(
    message: String,
) : SessionException(message)

/** An RPC method refused by the SDK before anything is sent. */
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
@Suppress("LargeClass", "TooManyFunctions")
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

        fun remaining() = -deadline.elapsedNow()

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
        val eventChannel: ChannelStream?,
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
    private val streamOpenRequests = mutableMapOf<Long, String>()
    private val notifications = Channel<JsonObject>(capacity = limits.maxQueuedNotifications)

    @Volatile
    private var channels: Map<UInt, ChannelStream> = emptyMap()
    private var nextId = 1L
    private var phase = Phase.PLAIN
    private var switchAfterId: Long? = null
    private var terminalCause: Throwable? = null
    private var connectionEstablished = false

    /** The failure that closed this session, or null while it is open. */
    @Volatile
    private var closedCause: Throwable? = null

    /** A plain-mode `events.subscribe` succeeded: this connection carries notifications only. */
    @Volatile
    private var plainSubscriptionOwnsConnection = false
    private var transportClosed = false
    private val transportCloseFailures = mutableListOf<Throwable>()

    /**
     * Pinned hello result, including advertised methods and capabilities. Every handshake validates
     * it against the typed contract. Use `HelloRpc.result(session)` to read the typed result.
     */
    @Volatile
    public lateinit var hello: JsonObject
        private set
    private val plainCodec = JsonLineCodec(limits.jsonLine)
    private val frameCodec = BinaryFrameCodec(limits.frame)
    private val reader: Job = scope.launch { receiveLoop() }

    /** What a stream-method reply must say about its channel. */
    internal enum class ChannelPolicy {
        /** The reply always names a channel; its absence breaks the contract. */
        REQUIRED,

        /** The reply names a channel in framed mode and none in plain mode. */
        WHEN_PRESENT,
    }

    /** Calls `hello` and settles the wire mode before returning the result. */
    private suspend fun connectHello(params: JsonObject): JsonElement {
        val framed = params["framed"] == JsonPrimitive(true)
        val result =
            callInternal(
                "hello",
                params,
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

    /**
     * The stream a pinned reply opened on [channel], or null when nothing opened it. A channel stays
     * registered for the life of the session, so a caller can still drain a stream Core already closed.
     */
    public fun stream(channel: UInt): ChannelStream? = channels[channel]

    /** Waits for the next server notification. Queue overflow fails the session rather than dropping messages. */
    public suspend fun receiveNotification(): JsonObject = notifications.receive()

    /** Whether the session ended, so no call, stream, or subscription can continue. */
    public val isClosed: Boolean
        get() = closedCause != null

    /** The failure that closed this session, for a caller that has to report why work stopped. */
    internal val closeCause: Throwable?
        get() = closedCause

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
                        val request = registerRequest(method, switchToFramed, deadline)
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
            routedResponse?.eventChannel?.let(::detachUnclaimedSubscription)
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
        method: String,
        switchToFramed: Boolean,
        deadline: TimeMark,
    ): Pair<Long, PendingRequest> =
        stateLock.withLock {
            ensureOpen()
            if (plainSubscriptionOwnsConnection) {
                throw PlainSubscriptionOwnsConnectionException(
                    "This plain-mode connection carries only event notifications after events.subscribe; " +
                        "Core ignores calls on it. Open a framed session for calls.",
                )
            }
            if (pending.size >= limits.maxPendingRequests) sessionFailure("Pending RPC limit reached")
            if (switchToFramed && phase != Phase.PLAIN) sessionFailure("Session is not in plain mode")
            if (nextId == Long.MAX_VALUE) sessionFailure("RPC request ID space exhausted")
            val id = nextId++
            val response = PendingRequest(deadline)
            pending[id] = response
            if (switchToFramed) switchAfterId = id
            if (method in STREAM_METHODS) streamOpenRequests[id] = method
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
            currentCoroutineContext().ensureActive()
            // A caller can stop waiting for the reply, but must not truncate a write on the shared wire.
            withContext(NonCancellable) {
                withTimeout(requestWrite.remaining()) {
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
        }
    }

    /**
     * Tells Core that [bytes] read on [channel] were consumed, so the stream may send more. The write
     * is not cancellable: a half-written frame would leave the connection unusable, and a caller that
     * walks away from a read must not take the session down with it. It is still bounded by the
     * session request timeout, so a Core that stops reading cannot pin that caller forever; a write
     * that runs out of time fails the session the way any other failed write does.
     */
    internal suspend fun creditChannel(
        channel: UInt,
        bytes: Int,
    ) {
        val payload = ByteArray(UINT_BYTES)
        for (index in 0 until UINT_BYTES) {
            payload[index] = (bytes ushr (index * BITS_PER_BYTE)).toByte()
        }
        withContext(NonCancellable) {
            withTimeout(limits.requestTimeoutMillis) { writeChannelFrame(channel, CREDIT_KIND.toUByte(), payload) }
        }
    }

    internal val jsonLineLimits: JsonLineLimits
        get() = limits.jsonLine

    /** Writes one frame on a logical channel; channel frames exist only after the framed switch. */
    @Suppress("TooGenericExceptionCaught")
    internal suspend fun writeChannelFrame(
        channel: UInt,
        kind: UByte,
        payload: ByteArray,
    ) {
        val bytes = frameCodec.encode(BinaryFrame(channel, kind, payload))
        writeLock.withLock {
            stateLock.withLock {
                ensureOpen()
                if (phase != Phase.FRAMED) sessionFailure("Channel $channel requires framed mode")
            }
            try {
                transport.writeFully(bytes)
            } catch (error: Exception) {
                val failure = error as? SessionException ?: SessionException("Channel write failed", error)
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
        frameCodec.feed(bytes, offset, length).forEach { frame -> routeFrame(frame) }
        return length
    }

    private suspend fun routeFrame(frame: BinaryFrame) {
        // Channel 0 carries JSON-RPC both ways; the pinned Core sends no stream frame there.
        if (frame.channel == RPC_CHANNEL) {
            if (frame.kind == DATA_KIND) processMessage(frame.payload.decodeToString(throwOnInvalidSequence = true))
            return
        }
        when (frame.kind.toInt()) {
            FrameKind.DATA -> deliverStreamData(frame)

            FrameKind.RESIZE -> deliverStreamResize(frame)

            FrameKind.CLOSE -> deliverStreamClose(frame)

            // CREDIT, FOCUS, FACTS and AUTOMATIC_INPUT travel viewer to Core, never toward a client.
            // An unknown kind is ignored, as the pinned Core ignores one from a viewer.
            else -> Unit
        }
    }

    private suspend fun deliverStreamData(frame: BinaryFrame) {
        val stream =
            channels[frame.channel]
                ?: sessionFailure("Core sent data on unregistered channel ${frame.channel}")
        stream.deliverData(frame.payload)
    }

    private suspend fun deliverStreamResize(frame: BinaryFrame) {
        val stream =
            channels[frame.channel]
                ?: sessionFailure("Core sent a resize on unregistered channel ${frame.channel}")
        if (frame.payload.size != RESIZE_PAYLOAD_BYTES) {
            sessionFailure("Core sent a resize of ${frame.payload.size} bytes, not $RESIZE_PAYLOAD_BYTES")
        }
        stream.deliverResize(
            cols = littleEndianUShort(frame.payload, 0),
            rows = littleEndianUShort(frame.payload, 2),
        )
    }

    private suspend fun deliverStreamClose(frame: BinaryFrame) {
        val stream = channels[frame.channel] ?: sessionFailure("Core closed unregistered channel ${frame.channel}")
        stream.deliverClose(parseCloseReason(frame.payload))
    }

    private fun littleEndianUShort(
        payload: ByteArray,
        offset: Int,
    ): UShort =
        (
            payload[offset].toUByte().toUInt() or
                (payload[offset + 1].toUByte().toUInt() shl BITS_PER_BYTE)
        ).toUShort()

    /** Registers the channel [method] opened, or returns null for a plain event subscription. */
    private fun openChannel(
        method: String,
        result: JsonElement?,
        policy: ChannelPolicy,
    ): ChannelStream? {
        val reply = result as? JsonObject ?: sessionFailure("$method returned no object")
        val field = reply["channel"]
        if (field == null || field is JsonNull) {
            if (policy == ChannelPolicy.WHEN_PRESENT && phase != Phase.FRAMED) {
                plainSubscriptionOwnsConnection = true
                return null
            }
            sessionFailure("$method returned no channel")
        }
        val primitive = field as? JsonPrimitive ?: sessionFailure("$method returned no channel")
        val channel = primitive.integerValue("$method returned an unusable channel") { it.toUIntOrNull() }
        if (channel == RPC_CHANNEL) sessionFailure("$method returned channel 0, which carries JSON-RPC")
        if (channel in channels) sessionFailure("Core reused channel $channel for $method")
        val stream =
            ChannelStream(
                channel,
                this,
                limits.requestTimeoutMillis,
                limits.maxBufferedStreamBytes,
                automaticInput = method == ATTACH_METHOD && confirmsAutomaticInput(reply),
            )
        channels = channels + (channel to stream)
        return stream
    }

    /**
     * Fails every request still pending when a plain subscription took over the connection, except
     * the subscribe reply being routed. Core reads plain lines one at a time, so a request still
     * pending here was written after the subscribe line and is never answered. Failing it now is the
     * honest outcome; waiting would end in a timeout that claims the call's outcome is unknown.
     */
    private fun failCallsDiscardedByPlainSubscription(answeredId: Long) {
        val discarded = pending.filterKeys { it != answeredId }
        discarded.values.forEach {
            it.response.completeExceptionally(
                PlainSubscriptionOwnsConnectionException(
                    "This call was written after events.subscribe on a plain-mode connection, which " +
                        "Core then turns notification-only, so Core discarded it unanswered.",
                ),
            )
        }
        streamOpenRequests.keys.removeAll(discarded.keys)
    }

    /**
     * The pinned rule needs both confirmations before kind 6 may be sent: a `hello.features` entry
     * and a `terminal.attach` reply of `automatic_input: true`. Anything else means the legacy DATA
     * path, which every Core accepts, because an old Core ignores an unknown local frame kind.
     */
    private fun confirmsAutomaticInput(reply: JsonObject): Boolean =
        helloListsFeature(AUTOMATIC_INPUT_FEATURE) &&
            (reply["automatic_input"] as? JsonPrimitive)?.booleanOrNull == true

    private fun helloListsFeature(feature: String): Boolean =
        (hello["features"] as? JsonArray)?.any { (it as? JsonPrimitive)?.content == feature } == true

    @Suppress("SwallowedException")
    private fun parseCloseReason(payload: ByteArray): ChannelCloseReason? {
        if (payload.isEmpty()) return null
        val element =
            try {
                Json.parseToJsonElement(payload.decodeToString(throwOnInvalidSequence = true))
            } catch (error: kotlinx.serialization.SerializationException) {
                sessionFailure("Core sent an unreadable close reason")
            }
        val fields = element as? JsonObject ?: sessionFailure("Core close reason is not an object")
        return ChannelCloseReason(
            reason = fields.nullableString("reason"),
            exitCode = fields.nullableInt("exit_code"),
            signal = fields.nullableInt("signal"),
            finishedMs = fields.nullableULong("finished_ms"),
            payload = fields,
        )
    }

    private fun JsonObject.nullableString(name: String): String? {
        val primitive = nullableScalar(name) ?: return null
        if (!primitive.isString) sessionFailure("Core close field $name is not a string")
        return primitive.content
    }

    private fun JsonObject.nullableInt(name: String): Int? {
        val primitive = nullableScalar(name) ?: return null
        return primitive.integerValue("Core close field $name is not an integer") { it.toIntOrNull() }
    }

    private fun JsonObject.nullableULong(name: String): ULong? {
        val primitive = nullableScalar(name) ?: return null
        return primitive.integerValue("Core close field $name is not an integer") { it.toULongOrNull() }
    }

    private fun JsonObject.nullableScalar(name: String): JsonPrimitive? {
        val element = this[name]
        if (element == null || element is JsonNull) return null
        return element as? JsonPrimitive ?: sessionFailure("Core close field $name is not a scalar")
    }

    private suspend fun processMessage(text: String) {
        when (val message = parseMessage(text)) {
            is IncomingMessage.Notification -> {
                if (notifications.trySend(message.envelope).isFailure) {
                    sessionFailure(
                        "Core filled the session's notification queue at its " +
                            "maxQueuedNotifications=${limits.maxQueuedNotifications} limit; read " +
                            "notifications as they arrive, or raise the limit, because a plain " +
                            "subscription that falls behind ends here",
                    )
                }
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
                writeLock.withLock { stateLock.withLock { routeResponseLocked(response) } }
            } else {
                stateLock.withLock { routeResponseLocked(response) }
            } ?: return
        val (waiter, reply) = routedResponse
        waiter.response.complete(reply)
    }

    /**
     * Settles one reply while [stateLock] is held: the mode switch, then any channel the reply opens,
     * then the waiting call. Opening the channel before the waiter resumes is what keeps the first
     * paint that arrives in the same read as the reply.
     */
    private fun routeResponseLocked(response: IncomingMessage.Response): Pair<PendingRequest, RoutedResponse>? {
        if (phase == Phase.CLOSED) return null
        settleModeSwitch(response)
        val pendingCall = pending[response.id]
        val inTime = pendingCall?.deadline?.hasPassedNow() == false
        val eventChannel =
            streamOpenRequests.remove(response.id)?.takeIf { response.error == null }?.let { method ->
                val stream = openChannel(method, response.result, STREAM_METHODS.getValue(method))
                if (stream == null) failCallsDiscardedByPlainSubscription(response.id)
                stream?.takeIf { method == EVENTS_SUBSCRIBE_METHOD && phase == Phase.FRAMED }
            }
        if (!inTime && eventChannel != null) detachUnclaimedSubscription(eventChannel)
        return pendingCall?.let { request ->
            val routed =
                request.routedResponse
                    ?: RoutedResponse(
                        response.result,
                        response.error,
                        inTime,
                        eventChannel.takeIf { inTime },
                    )
            request.routedResponse = routed
            request to routed
        }
    }

    private fun detachUnclaimedSubscription(stream: ChannelStream) {
        // Cleanup must run outside both the cancelled caller and the reader that routes the CLOSE reply.
        scope.launch { runCatching { stream.close() } }
    }

    private fun settleModeSwitch(response: IncomingMessage.Response) {
        if (response.id != switchAfterId) return
        switchAfterId = null
        if (response.error == null) {
            hello = parseHello(response.result, framed = true)
            phase = Phase.FRAMED
        }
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

    private suspend fun closeState(cause: Throwable): Boolean {
        if (phase == Phase.CLOSED) return false
        phase = Phase.CLOSED
        terminalCause = cause
        closedCause = cause
        pending.values.forEach { it.response.completeExceptionally(cause) }
        pending.clear()
        channels.values.forEach { it.sessionEnded(cause) }
        channels = emptyMap()
        notifications.close(cause)
        return true
    }

    private fun adoptHello(
        result: JsonElement?,
        framed: Boolean,
    ) {
        val parsed = parseHello(result, framed)
        try {
            decodeHelloResult(parsed)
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
        when {
            !requestMayHaveBeenSent || error is RpcOutcomeUnknownException -> error

            // Raised only for a request Core provably discarded, so the outcome is known, not unknown.
            error is PlainSubscriptionOwnsConnectionException -> error

            else -> RpcOutcomeUnknownException(method, error)
        }

    private fun sessionFailure(message: String): Nothing = throw SessionException(message)

    public companion object {
        private const val SUPPORTED_GENERATION = 1
        private const val RECEIVE_BUFFER_BYTES = 8192
        private const val RESIZE_PAYLOAD_BYTES = 4
        private const val RPC_CHANNEL = 0u
        private const val CREDIT_KIND = FrameKind.CREDIT
        private const val UINT_BYTES = 4
        private val DATA_KIND = FrameKind.DATA.toUByte()
        private val JSON_RPC_VERSION = JsonPrimitive("2.0")

        private const val ATTACH_METHOD = "terminal.attach"
        private const val EVENTS_SUBSCRIBE_METHOD = "events.subscribe"
        private const val AUTOMATIC_INPUT_FEATURE = "automatic_input"

        /** Pinned methods whose reply names a logical channel the session then routes. */
        internal val STREAM_METHODS: Map<String, ChannelPolicy> =
            mapOf(
                ATTACH_METHOD to ChannelPolicy.REQUIRED,
                EVENTS_SUBSCRIBE_METHOD to ChannelPolicy.WHEN_PRESENT,
            )

        /** Opens a session and performs the mandatory hello negotiation. */
        public suspend fun connect(
            transport: ByteStreamTransport,
            framed: Boolean = false,
            limits: SessionLimits = SessionLimits(),
        ): HerdrSession = connectWithHello(transport, buildJsonObject { put("framed", framed) }, limits)

        @Suppress("TooGenericExceptionCaught")
        internal suspend fun connectWithHello(
            transport: ByteStreamTransport,
            params: JsonObject,
            limits: SessionLimits,
        ): HerdrSession {
            val session = HerdrSession(transport, limits)
            try {
                session.connectHello(params)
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
