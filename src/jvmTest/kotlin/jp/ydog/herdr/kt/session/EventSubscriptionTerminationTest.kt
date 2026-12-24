package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.RemovedEvent
import jp.ydog.herdr.kt.events.SubscriptionEnd
import jp.ydog.herdr.kt.events.SubscriptionEndedException
import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val DATA_KIND = 0
private const val CLOSE_KIND = 2
private const val EVENT_CHANNEL = 1u
private const val READ_DEADLINE_MILLIS: Long = 2_000

/**
 * EVENT-02: what a caller observes when a subscription ends, and how the connection carries calls.
 * The behavior is named by [SubscriptionEndedException], [SubscriptionEnd], and
 * [PlainSubscriptionOwnsConnectionException].
 */
class EventSubscriptionTerminationTest {
    @Test
    fun coreCloseCarriesItsReason(): Unit =
        runBlocking {
            val transport = eventsTransport()
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                transport.respond(
                    frameBytes(EVENT_CHANNEL, CLOSE_KIND, """{"reason":"server_stop"}""".encodeToByteArray()),
                )
                val ended =
                    assertFailsWith<SubscriptionEndedException> {
                        withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }
                    }
                val end = assertIs<SubscriptionEnd.ClosedByCore>(ended.end)
                assertEquals("server_stop", assertNotNull(end.reason).reason)
            } finally {
                session.close()
            }
        }

    @Test
    fun anEmptyCoreCloseStillEndsTheSubscription(): Unit =
        runBlocking {
            val transport = eventsTransport()
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                transport.respond(frameBytes(EVENT_CHANNEL, CLOSE_KIND, ByteArray(0)))
                val ended =
                    assertFailsWith<SubscriptionEndedException> {
                        withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }
                    }
                assertEquals(null, assertIs<SubscriptionEnd.ClosedByCore>(ended.end).reason)
            } finally {
                session.close()
            }
        }

    @Test
    fun detachingReportsTheEchoedCloseAndEndsTheSubscription(): Unit =
        runBlocking {
            val transport = eventsTransport()
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                val closing = async { subscription.close() }
                transport.awaitSentFrame { it.channel == EVENT_CHANNEL && it.kind == CLOSE_KIND.toUByte() }
                transport.respond(frameBytes(EVENT_CHANNEL, CLOSE_KIND, ByteArray(0)))
                closing.await()
                val ended =
                    assertFailsWith<SubscriptionEndedException> {
                        withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }
                    }
                assertIs<SubscriptionEnd.ClosedByCore>(ended.end)
            } finally {
                session.close()
            }
        }

    @Test
    fun aFramedSubscribeReplyAfterTimeoutDetachesItsChannel(): Unit =
        runBlocking {
            val transport = eventsTransport(reply = null)
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val deadline = ManualRpcDeadline()
                val subscribe = async(deadline) { runCatching { Events.subscribe(session) } }
                withTimeout(READ_DEADLINE_MILLIS) {
                    val requestId = transport.awaitSubscribeRequestId()
                    deadline.expire()
                    assertIs<RpcOutcomeUnknownException>(subscribe.await().exceptionOrNull())
                    transport.respond(channelZeroResult(requestId, """{"channel":1,"seq":0,"terminals":[]}"""))
                    transport.awaitSentFrame { it.channel == EVENT_CHANNEL && it.kind == CLOSE_KIND.toUByte() }
                    transport.respond(frameBytes(EVENT_CHANNEL, CLOSE_KIND, ByteArray(0)))
                    assertEquals(JsonObject(emptyMap()), session.call("server.status"))
                }
            } finally {
                session.close()
            }
        }

    @Test
    fun cancellationAfterSubscribeReplyRoutingDetachesTheUnclaimedChannel(): Unit =
        runBlocking {
            val transport = eventsTransport(reply = null)
            val session = HerdrSession.connect(transport, framed = true)
            val dispatcher = PauseFirstDispatch()
            val subscribe = async(dispatcher, start = CoroutineStart.UNDISPATCHED) { Events.subscribe(session) }
            try {
                val requestId = withTimeout(READ_DEADLINE_MILLIS) { transport.awaitSubscribeRequestId() }
                transport.respond(channelZeroResult(requestId, """{"channel":1,"seq":0,"terminals":[]}"""))
                withTimeout(READ_DEADLINE_MILLIS) { dispatcher.queued.await() }
                assertNotNull(session.stream(EVENT_CHANNEL), "the reply must already have registered its channel")
                assertFalse(subscribe.isCompleted, "the caller must not have received the subscription yet")
                subscribe.cancel()
                dispatcher.resume()

                val close =
                    withTimeoutOrNull(READ_DEADLINE_MILLIS) {
                        transport.awaitSentFrame { it.channel == EVENT_CHANNEL && it.kind == CLOSE_KIND.toUByte() }
                    }
                assertNotNull(close, "the unclaimed event channel must receive CLOSE")
                assertTrue(close.payload.isEmpty())
                transport.respond(frameBytes(EVENT_CHANNEL, CLOSE_KIND, ByteArray(0)))
                assertFailsWith<CancellationException> { subscribe.await() }
                assertEquals(JsonObject(emptyMap()), session.call("server.status"))
            } finally {
                subscribe.cancel()
                dispatcher.resume()
                session.close()
            }
        }

    @Test
    fun aClosedSessionEndsTheSubscriptionWithItsCause(): Unit =
        runBlocking {
            val transport = eventsTransport()
            val session = HerdrSession.connect(transport, framed = true)
            val subscription = Events.subscribe(session)
            session.close()
            val ended =
                assertFailsWith<SubscriptionEndedException> {
                    withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }
                }
            val end = assertIs<SubscriptionEnd.SessionEnded>(ended.end)
            assertNotNull(end.cause, "the end must keep the failure that closed the session")
        }

    @Test
    fun aDroppedConnectionEndsAPlainSubscriptionAndKeepsReportingTheEnd(): Unit =
        runBlocking {
            val transport = plainTransport()
            val session = HerdrSession.connect(transport)
            val subscription = Events.subscribe(session)
            transport.cancelRead()
            val ended =
                assertFailsWith<SubscriptionEndedException> {
                    withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }
                }
            assertIs<SubscriptionEnd.SessionEnded>(ended.end)
            val again =
                assertFailsWith<SubscriptionEndedException> {
                    withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }
                }
            assertIs<SubscriptionEnd.SessionEnded>(again.end)
        }

    @Test
    fun aPlainSubscriptionCannotBeClosed(): Unit =
        runBlocking {
            val transport = plainTransport()
            val session = HerdrSession.connect(transport)
            try {
                val subscription = Events.subscribe(session)
                assertFailsWith<PlainSubscriptionOwnsConnectionException> { subscription.close() }
                transport.respond(
                    jsonLine(
                        """{"jsonrpc":"2.0","method":"event",""" +
                            """"params":{"seq":1,"type":"removed","terminal":"t7","data":{}}}""",
                    ),
                )
                assertEquals(
                    "t7",
                    assertIs<RemovedEvent>(withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }).terminal,
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun plainCloseAfterTheSessionEndedReturns(): Unit =
        runBlocking {
            val transport = plainTransport()
            val session = HerdrSession.connect(transport)
            val subscription = Events.subscribe(session)
            session.close()
            subscription.close()
            val ended =
                assertFailsWith<SubscriptionEndedException> {
                    withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }
                }
            assertIs<SubscriptionEnd.SessionEnded>(ended.end)
        }

    @Test
    fun aCallWrittenBeforeThePlainSubscribeReplyFailsAtOnce(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = false))
                        }

                        else -> {
                            null
                        }
                    }
                }
            val session = HerdrSession.connect(transport, limits = SessionLimits(requestTimeoutMillis = 20_000))
            try {
                val inFlight = async { runCatching { session.call("terminal.list") } }
                withTimeout(READ_DEADLINE_MILLIS) {
                    while ("terminal.list" !in transport.sentMethods) yield()
                }
                val subscribing = async { Events.subscribe(session) }
                withTimeout(READ_DEADLINE_MILLIS) {
                    while ("events.subscribe" !in transport.sentMethods) yield()
                }
                val subscribeId = transport.sentIds[transport.sentMethods.lastIndexOf("events.subscribe")]
                transport.respond(plainResult(subscribeId, """{"seq":0,"terminals":[],"channel":null}"""))
                subscribing.await()
                val outcome = withTimeout(READ_DEADLINE_MILLIS) { inFlight.await() }
                assertIs<PlainSubscriptionOwnsConnectionException>(outcome.exceptionOrNull())
            } finally {
                session.close()
            }
        }

    @Test
    fun framedCloseAfterTheSessionEndedReturns(): Unit =
        runBlocking {
            val transport = eventsTransport()
            val session = HerdrSession.connect(transport, framed = true)
            val subscription = Events.subscribe(session)
            session.close()
            subscription.close()
            val ended =
                assertFailsWith<SubscriptionEndedException> {
                    withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }
                }
            assertIs<SubscriptionEnd.SessionEnded>(ended.end)
        }

    @Test
    fun aKnownEventMissingAPinnedFieldFailsTheReadWithoutEndingTheSession(): Unit =
        runBlocking {
            val transport = eventsTransport()
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                transport.respond(
                    eventFrame(EVENT_CHANNEL, """{"seq":1,"type":"finished","terminal":"t7","data":{}}"""),
                )
                val failure =
                    assertFailsWith<SessionException> {
                        withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }
                    }
                assertFalse(failure is SubscriptionEndedException, "a decoder failure is not an ending")
                assertFalse(session.isClosed, "a decoder failure leaves the session open")
                transport.respond(
                    eventFrame(EVENT_CHANNEL, """{"seq":2,"type":"removed","terminal":"t7","data":{}}"""),
                )
                assertEquals(
                    "t7",
                    assertIs<RemovedEvent>(withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }).terminal,
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun aMalformedPlainEnvelopeEndsTheSessionWithItsCause(): Unit =
        runBlocking {
            val transport = plainTransport()
            val session = HerdrSession.connect(transport)
            try {
                val subscription = Events.subscribe(session)
                transport.respond(jsonLine("""{"jsonrpc":"1.0","method":"event","params":{"seq":1}}"""))
                val ended =
                    assertFailsWith<SubscriptionEndedException> {
                        withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }
                    }
                val cause = assertIs<SubscriptionEnd.SessionEnded>(ended.end).cause
                assertTrue(
                    cause.message.orEmpty().contains("not JSON-RPC 2.0"),
                    "the end must carry the session failure: ${cause.message}",
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun aCallAnsweredBeforeThePlainSubscribeReplyStillReturns(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = false))
                        }

                        "terminal.list" -> {
                            plainResult(request.requestId(), """{"terminals":[],"hidden_finished":0,"machines":[]}""")
                        }

                        else -> {
                            null
                        }
                    }
                }
            val session = HerdrSession.connect(transport)
            try {
                val caller = async { session.call("terminal.list") }
                withTimeout(READ_DEADLINE_MILLIS) {
                    while ("terminal.list" !in transport.sentMethods) yield()
                }
                val subscribing = async { Events.subscribe(session) }
                withTimeout(READ_DEADLINE_MILLIS) {
                    while ("events.subscribe" !in transport.sentMethods) yield()
                }
                val subscribeId = transport.sentIds[transport.sentMethods.lastIndexOf("events.subscribe")]
                transport.respond(plainResult(subscribeId, """{"seq":0,"terminals":[],"channel":null}"""))
                subscribing.await()
                val listed = withTimeout(READ_DEADLINE_MILLIS) { caller.await() } as JsonObject
                assertEquals("[]", listed.getValue("terminals").toString())
            } finally {
                session.close()
            }
        }

    @Test
    fun aPlainSubscriptionRefusesLaterCallsWithoutWritingThem(): Unit =
        runBlocking {
            val transport = plainTransport()
            val session = HerdrSession.connect(transport)
            try {
                Events.subscribe(session)
                assertFailsWith<PlainSubscriptionOwnsConnectionException> { session.call("terminal.list") }
                assertEquals(listOf("hello", "events.subscribe"), transport.sentMethods)
            } finally {
                session.close()
            }
        }

    @Test
    fun aFramedSubscriptionLeavesTheConnectionFreeForCalls(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "events.subscribe" -> {
                            channelZeroResult(request.requestId(), """{"seq":0,"terminals":[],"channel":1}""")
                        }

                        "terminal.list" -> {
                            channelZeroResult(
                                request.requestId(),
                                """{"terminals":[],"hidden_finished":0,"machines":[]}""",
                            )
                        }

                        else -> {
                            error("unexpected RPC $method")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                transport.respond(eventFrame(EVENT_CHANNEL, """{"seq":1,"type":"removed","terminal":"t1","data":{}}"""))
                assertEquals("t1", assertIs<RemovedEvent>(subscription.receive()).terminal)
                val listed = session.call("terminal.list")
                assertEquals("[]", (listed as JsonObject).getValue("terminals").toString())
                transport.respond(eventFrame(EVENT_CHANNEL, """{"seq":2,"type":"removed","terminal":"t2","data":{}}"""))
                assertEquals("t2", assertIs<RemovedEvent>(subscription.receive()).terminal)
                assertTrue(transport.sentMethods.containsAll(listOf("hello", "events.subscribe", "terminal.list")))
            } finally {
                session.close()
            }
        }

    @Test
    fun thePlainBacklogLimitIsTheSessionsPublicLimit(): Unit =
        runBlocking {
            val transport = plainTransport()
            val session = HerdrSession.connect(transport, limits = SessionLimits(maxQueuedNotifications = 2))
            try {
                val subscription = Events.subscribe(session)
                transport.respond(
                    plainEvent(1, "t1") + plainEvent(2, "t2") + plainEvent(3, "t3"),
                )
                withTimeout(READ_DEADLINE_MILLIS) {
                    while (!session.isClosed) yield()
                }
                assertEquals(
                    "t1",
                    assertIs<RemovedEvent>(withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }).terminal,
                )
                assertEquals(
                    "t2",
                    assertIs<RemovedEvent>(withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }).terminal,
                )
                val ended =
                    assertFailsWith<SubscriptionEndedException> {
                        withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }
                    }
                val cause = assertIs<SubscriptionEnd.SessionEnded>(ended.end).cause
                assertTrue(
                    cause.message.orEmpty().contains("maxQueuedNotifications=2"),
                    "the failure must name the limit the caller set: ${cause.message}",
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun aNewSessionAfterALossStartsFromItsOwnSnapshot(): Unit =
        runBlocking {
            val first = eventsTransport(reply = """{"seq":40,"terminals":[],"channel":1}""")
            val before = HerdrSession.connect(first, framed = true)
            try {
                val subscription = Events.subscribe(before)
                assertEquals(40uL, subscription.snapshot.seq)
                first.respond(
                    eventFrame(EVENT_CHANNEL, """{"seq":41,"type":"removed","terminal":"t1","data":{}}"""),
                )
                assertEquals(41uL, subscription.receive().seq)
            } finally {
                before.close()
            }

            val second = eventsTransport(reply = """{"seq":0,"terminals":[],"channel":1}""")
            val after = HerdrSession.connect(second, framed = true)
            try {
                val subscription = Events.subscribe(after)
                assertEquals(0uL, subscription.snapshot.seq, "a new session has its own snapshot")
                second.respond(eventFrame(EVENT_CHANNEL, """{"seq":1,"type":"removed","terminal":"t9","data":{}}"""))
                assertEquals(
                    "t9",
                    assertIs<RemovedEvent>(withTimeout(READ_DEADLINE_MILLIS) { subscription.receive() }).terminal,
                )
            } finally {
                after.close()
            }
        }
}

private suspend fun ScriptedTransport.awaitSubscribeRequestId(): Long {
    val request = awaitSentFrame { it.channel == 0u }
    return Json.parseToJsonElement(request.payload.decodeToString()).jsonObject.requestId()
}

private class PauseFirstDispatch : CoroutineDispatcher() {
    val queued = CompletableDeferred<Unit>()
    private val released = CompletableDeferred<Unit>()

    fun resume() {
        released.complete(Unit)
    }

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        if (queued.complete(Unit)) {
            released.invokeOnCompletion { Dispatchers.Default.dispatch(context, block) }
        } else {
            Dispatchers.Default.dispatch(context, block)
        }
    }
}

private fun eventsTransport(reply: String? = """{"seq":0,"terminals":[],"channel":1}"""): ScriptedTransport =
    ScriptedTransport { request, _ ->
        when (val method = request.methodName()) {
            "hello" -> {
                plainResult(request.requestId(), helloResult(framed = true))
            }

            "events.subscribe" -> {
                reply?.let { channelZeroResult(request.requestId(), it) }
            }

            "server.status" -> {
                channelZeroResult(request.requestId(), "{}")
            }

            else -> {
                error("unexpected RPC $method")
            }
        }
    }

private fun plainTransport(): ScriptedTransport =
    ScriptedTransport { request, _ ->
        when (val method = request.methodName()) {
            "hello" -> {
                plainResult(request.requestId(), helloResult(framed = false))
            }

            "events.subscribe" -> {
                plainResult(request.requestId(), """{"seq":0,"terminals":[],"channel":null}""")
            }

            else -> {
                error("unexpected RPC $method")
            }
        }
    }

private fun plainEvent(
    seq: Int,
    terminal: String,
): ByteArray =
    jsonLine(
        """{"jsonrpc":"2.0","method":"event",""" +
            """"params":{"seq":$seq,"type":"removed","terminal":"$terminal","data":{}}}""",
    )

private fun channelZeroResult(
    id: Long,
    result: String,
): ByteArray =
    frameBytes(
        0u,
        DATA_KIND,
        """{"jsonrpc":"2.0","id":$id,"result":$result}""".encodeToByteArray(),
    )

private fun eventFrame(
    channel: UInt,
    params: String,
): ByteArray =
    frameBytes(
        channel,
        DATA_KIND,
        """{"jsonrpc":"2.0","method":"event","params":$params}""".encodeToByteArray() + '\n'.code.toByte(),
    )

private fun frameBytes(
    channel: UInt,
    kind: Int,
    payload: ByteArray,
): ByteArray = BinaryFrameCodec().encode(BinaryFrame(channel, kind.toUByte(), payload))
