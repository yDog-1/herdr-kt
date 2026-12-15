package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreM2FirstPaintTest {
    @Test
    fun firstPaintThenLiveBytesAndTyping() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                val session = HerdrSession.connect(core.connectTransport(), framed = true)
                val terminal =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(listOf("sh", "-c", "echo first; while read l; do echo got-\$l; done")),
                    )
                try {
                    withTimeout(10_000) {
                        while (!TerminalReadRpc.read(session, terminal.address).text.contains("first")) delay(25)
                    }
                    val attached = TerminalAttachRpc.attach(session, 80u, 24u, terminal.address)
                    val stream = assertNotNull(session.stream(attached.channel))
                    val paint = assertNotNull(withTimeout(10_000) { stream.receive() } as? ChannelEvent.Data)
                    assertTrue(paint.bytes.decodeToString().contains("first"))
                    stream.write("hello\r".encodeToByteArray())
                    withTimeout(10_000) {
                        val output = StringBuilder()
                        while (!output.contains("got-hello")) {
                            when (val event = stream.receive()) {
                                is ChannelEvent.Data -> output.append(event.bytes.decodeToString())
                                is ChannelEvent.Resize -> Unit
                                is ChannelEvent.Closed -> error("channel closed before live output")
                            }
                        }
                    }
                } finally {
                    runCatching { TerminalKillRpc.kill(session, terminal.address) }
                    session.close()
                }
            }
        }
    }
}
