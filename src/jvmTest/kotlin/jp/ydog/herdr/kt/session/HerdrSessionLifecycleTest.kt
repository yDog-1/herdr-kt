package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HerdrSessionLifecycleTest {
    @Test
    fun reconnectNegotiatesFreshSessionStateWithoutReplayingAnUncertainWrite(): Unit =
        runBlocking {
            val written = CompletableDeferred<Unit>()
            val firstPeer = reconnectPeer(listOf("framed", "automatic_input"), written)
            val first = HerdrSession.connect(firstPeer, framed = true)
            val oldStream =
                try {
                    assertEquals(listOf("framed", "automatic_input"), HelloRpc.result(first).features)
                    val stream = attach(first)
                    stream.writeAutomaticInput(byteArrayOf(1))
                    val responseFrame = firstPeer.framesSent().single { it.channel == 1u }
                    assertEquals(6, responseFrame.kind.toInt())

                    val deadline = ManualRpcDeadline()
                    val change =
                        async(deadline, start = CoroutineStart.UNDISPATCHED) {
                            runCatching { first.call("doc.set", documentChange) }
                        }
                    withTimeout(5_000) {
                        written.await()
                        deadline.expire()
                        val failure = assertIs<RpcOutcomeUnknownException>(change.await().exceptionOrNull())
                        assertEquals("doc.set", failure.method)
                    }
                    stream
                } finally {
                    first.close()
                }

            val secondPeer = reconnectPeer(listOf("framed"))
            val second = HerdrSession.connect(secondPeer, framed = true)
            try {
                assertEquals(listOf("framed"), HelloRpc.result(second).features)
                assertNull(second.stream(1u), "The old attach must not register a channel on the new connection")
                val newStream = attach(second)
                val closed = assertFailsWith<SessionException> { oldStream.write(byteArrayOf(2)) }
                assertSame(closed, assertFailsWith<SessionException> { oldStream.writeAutomaticInput(byteArrayOf()) })
                newStream.writeAutomaticInput(byteArrayOf(3))
                val responseFrame = secondPeer.framesSent().single { it.channel == 1u }
                assertEquals(0, responseFrame.kind.toInt())
            } finally {
                second.close()
            }
            assertEquals(listOf("hello", "terminal.attach", "doc.set"), firstPeer.sentMethods)
            assertEquals(listOf("hello", "terminal.attach"), secondPeer.sentMethods)
        }

    @Test
    fun deadlineBeforeTheWriteReportsATimeoutWithoutClosingTheSession(): Unit =
        runBlocking {
            val peer = respondingPeer()
            val session = HerdrSession.connect(peer)
            try {
                peer.holdNextWrite()
                val first = async { session.call("server.status") }
                withTimeout(5_000) { peer.awaitWriteHeld() }
                val deadline = ManualRpcDeadline()
                val queued =
                    async(deadline, start = CoroutineStart.UNDISPATCHED) {
                        runCatching { session.call("doc.set", documentChange) }
                    }
                withTimeout(5_000) {
                    deadline.expire()
                    assertIs<TimeoutCancellationException>(queued.await().exceptionOrNull())
                    peer.releaseHeldWrite()
                    first.await()
                }
                assertEquals(listOf("hello", "server.status"), peer.sentMethods)
                assertFalse(session.isClosed)
            } finally {
                peer.releaseHeldWrite()
                session.close()
            }
        }

    @Test
    fun cancellingDuringARequestWriteLeavesTheSharedSessionUsable(): Unit =
        runBlocking {
            val peer = respondingPeer()
            val session = HerdrSession.connect(peer)
            try {
                peer.holdNextWrite()
                val call = async { session.call("server.status") }
                withTimeout(5_000) {
                    peer.awaitWriteHeld()
                    call.cancel()
                    yield()
                    peer.releaseHeldWrite()
                    call.join()
                    session.call("server.status")
                }
                assertEquals(listOf("hello", "server.status", "server.status"), peer.sentMethods)
                assertFalse(session.isClosed)
            } finally {
                peer.releaseHeldWrite()
                session.close()
            }
        }

    @Test
    fun callerCancellationWinsWhenTheInFlightWriteFails(): Unit =
        runBlocking {
            val peer = respondingPeer()
            val session = HerdrSession.connect(peer)
            try {
                peer.holdNextWrite()
                val outcome = CompletableDeferred<Throwable?>()
                val call =
                    async {
                        outcome.complete(runCatching { session.call("doc.set", documentChange) }.exceptionOrNull())
                    }
                withTimeout(5_000) {
                    peer.awaitWriteHeld()
                    call.cancel()
                    peer.failHeldWrite(IOException("scripted transport failure"))
                    call.join()
                    assertIs<CancellationException>(outcome.await())
                    peer.awaitClosed()
                }
                assertTrue(session.isClosed)
                assertEquals(listOf("hello"), peer.sentMethods)
            } finally {
                session.close()
            }
        }

    @Test
    fun failedHelloPreservesWriteFailureWhenShutdownAlsoFails(): Unit =
        runBlocking {
            val peer = respondingPeer()
            val closeFailure = IOException("transport could not close on its first attempt")
            peer.failNextCloseWith(closeFailure)
            peer.failNextWriteAfterOneByte()

            val failure = assertFailsWith<RpcOutcomeUnknownException> { HerdrSession.connect(peer) }

            assertEquals("hello", failure.method)
            val causes = generateSequence<Throwable>(failure) { it.cause }.toList()
            assertTrue(causes.any { it is CancellationException })
            assertTrue(causes.any { closeFailure in it.suppressed })
            assertTrue(peer.closed)
        }

    @Test
    fun failedShutdownDoesNotReplaceUnknownOutcomeAndCloseRetriesOnlyUntilSuccessful(): Unit =
        runBlocking {
            val peer = respondingPeer()
            val session = HerdrSession.connect(peer)
            try {
                peer.failNextClose()
                peer.failNextWriteAfterOneByte()
                val failure = assertFailsWith<RpcOutcomeUnknownException> { session.call("doc.set", documentChange) }
                assertEquals("doc.set", failure.method)
                assertTrue(session.isClosed)
                assertFalse(peer.closed)

                session.close()
                session.close()
                assertTrue(peer.closed)
                assertEquals(2, peer.closeAttempts)
            } finally {
                session.close()
            }
        }

    @Test
    fun aConfirmedRpcErrorStaysKnownWhenTheWriteLaterFails(): Unit =
        runBlocking {
            val peer =
                ScriptedTransport { request, _ ->
                    val id = request.requestId()
                    if (request.methodName() == "hello") {
                        plainResult(id, helloResult())
                    } else {
                        jsonLine("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32602,"message":"Invalid params"}}""")
                    }
                }
            val session = HerdrSession.connect(peer)
            try {
                peer.failNextWriteAfterReply()
                val failure = assertFailsWith<RpcException> { session.call("doc.set") }
                assertEquals(-32602, failure.code)
                withTimeout(5_000) { peer.awaitClosed() }
                assertEquals(listOf("hello", "doc.set"), peer.sentMethods)
            } finally {
                session.close()
            }
        }

    private fun respondingPeer() =
        ScriptedTransport { request, _ ->
            val result = if (request.methodName() == "hello") helloResult() else """{"ok":true}"""
            plainResult(request.requestId(), result)
        }

    private fun reconnectPeer(
        features: List<String>,
        written: CompletableDeferred<Unit>? = null,
    ) = ScriptedTransport { request, _ ->
        val id = request.requestId()
        when (val method = request.methodName()) {
            "hello" -> {
                plainResult(id, helloResult(framed = true, features = features))
            }

            "terminal.attach" -> {
                val reply = """{"jsonrpc":"2.0","id":$id,"result":{"channel":1,"automatic_input":true}}"""
                BinaryFrameCodec().encode(BinaryFrame(0u, 0u, reply.encodeToByteArray()))
            }

            "doc.set" -> {
                checkNotNull(written) { "The new session must not replay doc.set" }.complete(Unit)
                null
            }

            else -> {
                error("Unexpected RPC $method")
            }
        }
    }

    private suspend fun attach(session: HerdrSession): ChannelStream {
        session.call(
            "terminal.attach",
            buildJsonObject {
                put("terminal", "t1")
                put("cols", 80)
                put("rows", 24)
            },
        )
        return assertNotNull(session.stream(1u))
    }

    private val documentChange =
        buildJsonObject {
            put("name", "lifecycle")
            put("value", "changed")
            put("version", 0)
        }
}

@OptIn(InternalCoroutinesApi::class)
internal class ManualRpcDeadline :
    CoroutineDispatcher(),
    Delay {
    private val timeouts = Channel<Runnable>(Channel.UNLIMITED)

    suspend fun expire() = timeouts.receive().run()

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) = Dispatchers.Default.dispatch(context, block)

    override fun invokeOnTimeout(
        timeMillis: Long,
        block: Runnable,
        context: CoroutineContext,
    ): DisposableHandle {
        check(timeouts.trySend(block).isSuccess)
        return DisposableHandle { }
    }

    override fun scheduleResumeAfterDelay(
        timeMillis: Long,
        continuation: CancellableContinuation<Unit>,
    ): Unit = error("Only the RPC timeout is controlled by this dispatcher")
}
