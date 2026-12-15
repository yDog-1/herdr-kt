package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.session.RpcOutcomeUnknownException
import jp.ydog.herdr.kt.session.SessionException
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class PinnedCoreDisconnectTest {
    @Test
    fun callsAfterDisconnectFailWithoutWritingOrWaitingForReply() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val transport = WriteCountingTransport(LocalProcessTransport.start(core.transportConfig()))
                val session = HelloRpc.connect(transport, framed = Optional.Value(true))
                try {
                    assertEquals(0uL, DocGetRpc.get(session, "herdr-app").version)
                    core.stopServer()
                    assertFailsWith<SessionException> {
                        withTimeout(10_000) { session.receiveNotification() }
                    }
                    assertTrue(session.isClosed)

                    val writes = transport.writes.get()
                    assertTrue(writes > 0)
                    val elapsed =
                        measureTime {
                            val failure =
                                assertFailsWith<SessionException> {
                                    withTimeout(1_000) { DocGetRpc.get(session, "herdr-app") }
                                }
                            assertFalse(failure is RpcOutcomeUnknownException)
                        }
                    assertTrue(elapsed < 1.seconds, "disconnected doc.get took $elapsed")
                    assertEquals(writes, transport.writes.get(), "disconnected doc.get attempted a transport write")
                } finally {
                    session.close()
                }
            }
        }
    }

    private class WriteCountingTransport(
        private val delegate: ByteStreamTransport,
    ) : ByteStreamTransport by delegate {
        val writes = AtomicInteger()

        override suspend fun write(
            source: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            writes.incrementAndGet()
            return delegate.write(source, offset, length)
        }
    }
}
