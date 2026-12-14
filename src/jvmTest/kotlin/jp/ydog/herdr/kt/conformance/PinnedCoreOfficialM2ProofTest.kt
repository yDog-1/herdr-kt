package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.readTextUntil
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class PinnedCoreOfficialM2ProofTest {
    @Test
    fun firstPaintThenTypingAndLiveOutput() =
        withCore { session ->
            val terminal = run(session, "echo first; while read -r l; do echo got-\$l; done")
            withTimeout(8_000) {
                while (!TerminalReadRpc.read(session, terminal).text.contains("first")) delay(20)
            }
            val stream = attach(session, terminal, 80u, 24u)
            assertContains(stream.readTextUntil("first"), "first")
            stream.write("hello\r".encodeToByteArray())
            assertContains(stream.readTextUntil("got-hello"), "got-hello")
        }

    @Test
    fun focusResizeAndObserverPreserveLeadership() =
        withCore { session ->
            val terminal = run(session, "read -r line")
            val a = attach(session, terminal, 100u, 30u)
            awaitSize(session, terminal, 100u, 30u)
            val b = attach(session, terminal, 80u, 24u)
            awaitSize(session, terminal, 80u, 24u)
            a.focus(true)
            awaitSize(session, terminal, 100u, 30u)
            val observer = attach(session, terminal, 50u, 10u, observe = true)
            assertEquals(100u.toUShort() to 30u.toUShort(), size(session, terminal))
            b.resize(90u, 20u)
            awaitSize(session, terminal, 90u, 20u)
            a.close()
            b.close()
            awaitSize(session, terminal, 200u, 120u)
            observer.close()
        }

    @Test
    fun finishedViewerReceivesExitAndCannotReattach() =
        withCore { session ->
            val terminal = run(session, "read -r x; exit 7")
            val stream = attach(session, terminal, 80u, 24u)
            stream.write("\r".encodeToByteArray())
            val closed =
                withTimeout(8_000) {
                    while (true) {
                        val event = stream.receive()
                        if (event is ChannelEvent.Closed) return@withTimeout event
                    }
                    @Suppress("UNREACHABLE_CODE")
                    error("unreachable")
                }
            assertEquals(7, closed.reason?.exitCode)
            val failure = assertFailsWith<RpcException> { attach(session, terminal, 80u, 24u) }
            assertEquals(
                "finished",
                failure.data
                    ?.jsonObject
                    ?.get("kind")
                    ?.jsonPrimitive
                    ?.content,
            )
        }

    private suspend fun run(
        session: HerdrSession,
        script: String,
    ): String = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", script))).address

    private suspend fun attach(
        session: HerdrSession,
        terminal: String,
        cols: UShort,
        rows: UShort,
        observe: Boolean = false,
    ): ChannelStream {
        val result =
            TerminalAttachRpc.attach(
                session,
                cols = cols,
                rows = rows,
                terminal = terminal,
                observe = Optional.Value(observe),
            )
        return assertNotNull(session.stream(result.channel))
    }

    private suspend fun size(
        session: HerdrSession,
        terminal: String,
    ): Pair<UShort, UShort> {
        val record = TerminalGetRpc.get(session, terminal)
        return record.cols to record.rows
    }

    private suspend fun awaitSize(
        session: HerdrSession,
        terminal: String,
        cols: UShort,
        rows: UShort,
    ) {
        withTimeout(8_000) {
            while (size(session, terminal) != cols to rows) delay(20)
        }
    }

    private fun withCore(test: suspend (HerdrSession) -> Unit) {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val session = HerdrSession.connect(transport, framed = true)
                    try {
                        test(session)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }
}
