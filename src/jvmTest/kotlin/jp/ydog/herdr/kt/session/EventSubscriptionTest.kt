package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.events.DocEvent
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.HeartbeatNotification
import jp.ydog.herdr.kt.events.KeepEvent
import jp.ydog.herdr.kt.events.MissedNotification
import jp.ydog.herdr.kt.events.RemovedEvent
import jp.ydog.herdr.kt.events.SubscriptionEndedException
import jp.ydog.herdr.kt.events.UnknownEvent
import jp.ydog.herdr.kt.events.UnknownNotification
import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.protocol.JsonLineLimits
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val DATA_KIND = 0
private const val CREDIT_KIND = 1
private const val CLOSE_KIND = 2
private const val EVENT_CHANNEL = 1u
private val LONG_ADDRESS = "t".repeat(200)
private const val EVENT_LINE_LIMIT = 256

private const val TERMINAL_RECORD =
    """{"address":"t7","labels":{},"argv":["sh"],"cwd":"/tmp","state":"live","created_ms":4,""" +
        """"screen":"main","cols":80,"rows":24}"""

class EventSubscriptionTest {
    @Test
    fun subscribeSendsThePinnedParamsOpensItsChannelAndReturnsTheSnapshot(): Unit =
        runBlocking {
            val sent = mutableListOf<Pair<String, JsonObject>>()
            val transport =
                eventsTransport(
                    reply = """{"seq":4,"terminals":[$TERMINAL_RECORD],"channel":1}""",
                    sent = sent,
                )
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription =
                    Events.subscribe(
                        session,
                        terminal = "t7",
                        childrenOf = "t3",
                        labels = mapOf("team" to "red"),
                        docs = listOf("app", "job.*"),
                    )
                assertEquals(4uL, subscription.snapshot.seq)
                assertEquals(listOf("t7"), subscription.snapshot.terminals.map { it.address })
                assertEquals(
                    80.toUShort(),
                    subscription.snapshot.terminals
                        .single()
                        .cols,
                )
                assertNotNull(session.stream(EVENT_CHANNEL), "subscribe must register its channel")
                assertEquals("events.subscribe", sent.last().first)
                assertEquals(
                    """{"children_of":"t3","docs":["app","job.*"],"labels":{"team":"red"},"terminal":"t7"}""",
                    sent.last().second.toString(),
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun framedSubscribeRequiresAChannel(): Unit =
        runBlocking {
            for (reply in listOf("""{"seq":0,"terminals":[]}""", """{"seq":0,"terminals":[],"channel":null}""")) {
                val session = HerdrSession.connect(eventsTransport(reply), framed = true)
                try {
                    assertFailsWith<SessionException> { Events.subscribe(session) }
                } finally {
                    session.close()
                }
            }
        }

    @Test
    fun keepsTwoSubscriptionsOnTheirOwnChannels(): Unit =
        runBlocking {
            var channel = 1
            val transport =
                ScriptedTransport { request, _ ->
                    when (val method = request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult(framed = true))
                        }

                        "events.subscribe" -> {
                            channelZeroResult(
                                request.requestId(),
                                """{"seq":0,"terminals":[],"channel":${channel++}}""",
                            )
                        }

                        else -> {
                            error("unexpected RPC $method")
                        }
                    }
                }
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val first = Events.subscribe(session)
                val second = Events.subscribe(session)
                assertNotNull(session.stream(1u))
                assertNotNull(session.stream(2u))
                transport.respond(
                    eventFrame(1u, """{"seq":1,"type":"removed","terminal":"t1","data":{}}""") +
                        eventFrame(2u, """{"seq":2,"type":"removed","terminal":"t2","data":{}}"""),
                )
                assertEquals("t1", assertIs<RemovedEvent>(first.receive()).terminal)
                assertEquals("t2", assertIs<RemovedEvent>(second.receive()).terminal)
            } finally {
                session.close()
            }
        }

    @Test
    fun dropsEventsAtOrBelowTheDeliveredSequence(): Unit =
        runBlocking {
            val transport = eventsTransport(reply = """{"seq":5,"terminals":[],"channel":1}""")
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                transport.respond(
                    eventFrame(EVENT_CHANNEL, """{"seq":5,"type":"removed","terminal":"t7","data":{}}""") +
                        eventFrame(EVENT_CHANNEL, """{"seq":6,"type":"removed","terminal":"t7","data":{}}""") +
                        eventFrame(EVENT_CHANNEL, """{"seq":6,"type":"removed","terminal":"t7","data":{}}""") +
                        eventFrame(EVENT_CHANNEL, """{"seq":7,"type":"keep","terminal":"t7","data":{"keep":true}}"""),
                )
                assertEquals(6uL, subscription.receive().seq)
                val next = subscription.receive()
                assertEquals(7uL, next.seq)
                assertIs<KeepEvent>(next)
            } finally {
                session.close()
            }
        }

    @Test
    fun readsEveryLineAChannelFrameCarries(): Unit =
        runBlocking {
            val transport = eventsTransport(reply = """{"seq":0,"terminals":[],"channel":1}""")
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                transport.respond(
                    rangeFrame(
                        EVENT_CHANNEL,
                        eventLine("""{"seq":1,"type":"removed","terminal":"t1","data":{}}""") + "\n" +
                            eventLine("""{"seq":2,"type":"removed","terminal":"t2","data":{}}""") + "\n",
                    ),
                )
                assertEquals("t1", assertIs<RemovedEvent>(subscription.receive()).terminal)
                assertEquals("t2", assertIs<RemovedEvent>(subscription.receive()).terminal)
            } finally {
                session.close()
            }
        }

    @Test
    fun heartbeatsCarryTheCurrentSequenceAndRaiseTheFloor(): Unit =
        runBlocking {
            val transport = eventsTransport(reply = """{"seq":0,"terminals":[],"channel":1}""")
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                transport.respond(notificationFrame("""{"jsonrpc":"2.0","method":"heartbeat","params":{"seq":9}}"""))
                val heartbeat = withTimeout(1_000) { subscription.receive() }
                assertEquals(9uL, assertIs<HeartbeatNotification>(heartbeat).seq)
                transport.respond(
                    eventFrame(EVENT_CHANNEL, """{"seq":9,"type":"removed","terminal":"t7","data":{}}""") +
                        eventFrame(EVENT_CHANNEL, """{"seq":10,"type":"removed","terminal":"t7","data":{}}"""),
                )
                assertEquals(10uL, subscription.receive().seq)
            } finally {
                session.close()
            }
        }

    @Test
    fun missedReplacesTheSnapshotAndRaisesTheFloor(): Unit =
        runBlocking {
            val transport = eventsTransport(reply = """{"seq":1,"terminals":[],"channel":1}""")
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                transport.respond(
                    eventFrame(EVENT_CHANNEL, """{"seq":2,"type":"removed","terminal":"t1","data":{}}""") +
                        notificationFrame(
                            """{"jsonrpc":"2.0","method":"missed",""" +
                                """"params":{"seq":10,"terminals":[$TERMINAL_RECORD]}}""",
                        ) +
                        eventFrame(EVENT_CHANNEL, """{"seq":10,"type":"removed","terminal":"t2","data":{}}""") +
                        eventFrame(EVENT_CHANNEL, """{"seq":11,"type":"removed","terminal":"t3","data":{}}"""),
                )
                assertEquals(2uL, subscription.receive().seq)
                val missed = assertIs<MissedNotification>(subscription.receive())
                assertEquals(10uL, missed.snapshot.seq)
                assertEquals(listOf("t7"), missed.snapshot.terminals.map { it.address })
                assertEquals(10uL, subscription.snapshot.seq)
                assertEquals(listOf("t7"), subscription.snapshot.terminals.map { it.address })
                assertEquals("t3", assertIs<RemovedEvent>(subscription.receive()).terminal)
            } finally {
                session.close()
            }
        }

    @Test
    fun keepsAnUnknownEventTypeAndItsWholeParams(): Unit =
        runBlocking {
            val transport = eventsTransport(reply = """{"seq":0,"terminals":[],"channel":1}""")
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                val line = """{"seq":1,"type":"brand_new","terminal":"t7","data":{"x":1},"extra":true}"""
                transport.respond(eventFrame(EVENT_CHANNEL, line))
                val unknown = assertIs<UnknownEvent>(subscription.receive())
                assertEquals("brand_new", unknown.type)
                assertEquals("""{"x":1}""", unknown.data.toString())
                assertTrue(unknown.params.getValue("extra").toString() == "true")
            } finally {
                session.close()
            }
        }

    @Test
    fun unknownMethodSequenceDoesNotDiscardEvents(): Unit =
        runBlocking {
            val transport = eventsTransport(reply = """{"seq":0,"terminals":[],"channel":1}""")
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                transport.respond(
                    notificationFrame("""{"jsonrpc":"2.0","method":"future","params":{"seq":99}}""") +
                        eventFrame(EVENT_CHANNEL, """{"seq":1,"type":"removed","terminal":"t7","data":{}}"""),
                )
                subscription.receive()
                assertEquals("t7", assertIs<RemovedEvent>(withTimeout(1_000) { subscription.receive() }).terminal)
            } finally {
                session.close()
            }
        }

    @Test
    fun unknownMethodsPreserveAbsentAndArrayParams(): Unit =
        runBlocking {
            val transport = eventsTransport(reply = """{"seq":0,"terminals":[],"channel":1}""")
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                transport.respond(
                    notificationFrame("""{"jsonrpc":"2.0","method":"future"}""") +
                        notificationFrame("""{"jsonrpc":"2.0","method":"future","params":[1,"two"]}"""),
                )
                assertEquals<JsonElement?>(null, assertIs<UnknownNotification>(subscription.receive()).params)
                assertEquals<JsonElement?>(
                    Json.parseToJsonElement("""[1,"two"]"""),
                    assertIs<UnknownNotification>(subscription.receive()).params,
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun documentEventsHaveNoTerminal(): Unit =
        runBlocking {
            val transport = eventsTransport(reply = """{"seq":0,"terminals":[],"channel":1}""")
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session, docs = listOf("app"))
                transport.respond(
                    eventFrame(EVENT_CHANNEL, """{"seq":1,"type":"doc","data":{"name":"app","version":2}}"""),
                )
                val doc = assertIs<DocEvent>(subscription.receive())
                assertEquals("app", doc.name)
                assertEquals(2uL, doc.version)
            } finally {
                session.close()
            }
        }

    @Test
    fun creditsTheEventChannelForWhatItRead(): Unit =
        runBlocking {
            val transport = eventsTransport(reply = """{"seq":0,"terminals":[],"channel":1}""")
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                val line = eventLine("""{"seq":1,"type":"removed","terminal":"t7","data":{}}""") + "\n"
                transport.respond(rangeFrame(EVENT_CHANNEL, line))
                subscription.receive()
                val credit =
                    withTimeout(1_000) {
                        transport.awaitSentFrame { it.channel == EVENT_CHANNEL && it.kind == CREDIT_KIND.toUByte() }
                    }
                assertContentEquals(littleEndianInt(line.encodeToByteArray().size), credit.payload)
            } finally {
                session.close()
            }
        }

    @Test
    fun creditsUtf8BytesAcrossTheInitialWindow(): Unit =
        runBlocking {
            val transport = eventsTransport(reply = """{"seq":0,"terminals":[],"channel":1}""")
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                val payload = "é".repeat(4_000)
                var total = 0
                for (seq in 1..35) {
                    val line = eventLine("""{"seq":$seq,"type":"future","data":{"text":"$payload"}}""") + "\n"
                    val bytes = line.encodeToByteArray().size
                    total += bytes
                    transport.respond(rangeFrame(EVENT_CHANNEL, line))
                    assertEquals(seq.toULong(), subscription.receive().seq)
                    val credit =
                        withTimeout(1_000) {
                            transport.awaitSentFrame {
                                it.channel == EVENT_CHANNEL && it.kind == CREDIT_KIND.toUByte()
                            }
                        }
                    assertContentEquals(littleEndianInt(bytes), credit.payload)
                }
                assertTrue(total > 256 * 1024)
            } finally {
                session.close()
            }
        }

    @Test
    fun anOversizedEventLineFailsTheSubscriptionAsASessionError(): Unit =
        runBlocking {
            val transport = eventsTransport(reply = """{"seq":0,"terminals":[],"channel":1}""")
            val limits = SessionLimits(jsonLine = JsonLineLimits(EVENT_LINE_LIMIT))
            val session = HerdrSession.connect(transport, framed = true, limits = limits)
            try {
                val subscription = Events.subscribe(session)
                val line = eventLine("""{"seq":1,"type":"removed","terminal":"$LONG_ADDRESS","data":{}}""") + "\n"
                transport.respond(rangeFrame(EVENT_CHANNEL, line))
                val failure = assertFailsWith<SessionException> { withTimeout(1_000) { subscription.receive() } }
                assertTrue(failure !is SubscriptionEndedException, "an over-limit line is not an ending")
                assertTrue(!session.isClosed, "an over-limit event line leaves the session open")
            } finally {
                session.close()
            }
        }

    @Test
    fun closeSendsAnEmptyCloseAndWaitsForCoresAnswer(): Unit =
        runBlocking {
            val transport = eventsTransport(reply = """{"seq":0,"terminals":[],"channel":1}""")
            val session = HerdrSession.connect(transport, framed = true)
            try {
                val subscription = Events.subscribe(session)
                val closing = async { subscription.close() }
                val close =
                    withTimeout(1_000) {
                        transport.awaitSentFrame { it.channel == EVENT_CHANNEL && it.kind == CLOSE_KIND.toUByte() }
                    }
                assertContentEquals(ByteArray(0), close.payload)
                transport.respond(frameBytes(EVENT_CHANNEL, CLOSE_KIND, ByteArray(0)))
                closing.await()
            } finally {
                session.close()
            }
        }

    @Test
    fun plainHeartbeatDoesNotDiscardAnEarlierQueuedEvent(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    when (request.methodName()) {
                        "hello" -> {
                            plainResult(request.requestId(), helloResult())
                        }

                        "events.subscribe" -> {
                            plainResult(request.requestId(), """{"seq":4,"terminals":[],"channel":null}""")
                        }

                        else -> {
                            error("unexpected request")
                        }
                    }
                }
            val session = HerdrSession.connect(transport)
            try {
                val subscription = Events.subscribe(session)
                transport.respond(
                    jsonLine("""{"jsonrpc":"2.0","method":"heartbeat","params":{"seq":9}}""") +
                        jsonLine(eventLine("""{"seq":9,"type":"removed","terminal":"t7","data":{}}""")),
                )
                assertIs<HeartbeatNotification>(withTimeout(1_000) { subscription.receive() })
                assertEquals("t7", assertIs<RemovedEvent>(withTimeout(1_000) { subscription.receive() }).terminal)
            } finally {
                session.close()
            }
        }

    @Test
    fun plainSubscriptionReadsNotificationsWithoutAChannel(): Unit =
        runBlocking {
            for (reply in listOf("""{"seq":2,"terminals":[],"channel":null}""", """{"seq":2,"terminals":[]}""")) {
                val sent = mutableListOf<Pair<String, JsonObject>>()
                val transport =
                    ScriptedTransport { request, _ ->
                        sent += request.methodName() to
                            request.getValue("params").jsonObject
                        when (val method = request.methodName()) {
                            "hello" -> plainResult(request.requestId(), helloResult(framed = false))
                            "events.subscribe" -> plainResult(request.requestId(), reply)
                            else -> error("unexpected RPC $method")
                        }
                    }
                val session = HerdrSession.connect(transport)
                try {
                    val subscription = Events.subscribe(session)
                    assertEquals(2uL, subscription.snapshot.seq)
                    transport.respond(
                        jsonLine(
                            """{"jsonrpc":"2.0","method":"event","params":{""" +
                                """"seq":3,"type":"removed","terminal":"t7","data":{}}}""",
                        ),
                    )
                    assertEquals(3uL, subscription.receive().seq)
                    assertTrue(transport.sentFrames.isEmpty(), "plain mode sends no frames")
                    assertEquals("""{}""", sent.last().second.toString())
                } finally {
                    session.close()
                }
            }
        }
}

private fun eventsTransport(
    reply: String,
    sent: MutableList<Pair<String, JsonObject>>? = null,
): ScriptedTransport =
    ScriptedTransport { request, _ ->
        sent?.add(request.methodName() to request.getValue("params").jsonObject)
        when (val method = request.methodName()) {
            "hello" -> plainResult(request.requestId(), helloResult(framed = true))
            "events.subscribe" -> channelZeroResult(request.requestId(), reply)
            else -> error("unexpected RPC $method")
        }
    }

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
): ByteArray = rangeFrame(channel, eventLine(params) + "\n")

private fun eventLine(params: String): String = """{"jsonrpc":"2.0","method":"event","params":$params}"""

private fun rangeFrame(
    channel: UInt,
    lines: String,
): ByteArray = frameBytes(channel, DATA_KIND, lines.encodeToByteArray())

private fun notificationFrame(line: String): ByteArray = rangeFrame(EVENT_CHANNEL, line + "\n")

private fun frameBytes(
    channel: UInt,
    kind: Int,
    payload: ByteArray,
): ByteArray = BinaryFrameCodec().encode(BinaryFrame(channel, kind.toUByte(), payload))

private fun littleEndianInt(value: Int): ByteArray =
    byteArrayOf(
        (value and 0xff).toByte(),
        ((value shr 8) and 0xff).toByte(),
        ((value shr 16) and 0xff).toByte(),
        ((value shr 24) and 0xff).toByte(),
    )
