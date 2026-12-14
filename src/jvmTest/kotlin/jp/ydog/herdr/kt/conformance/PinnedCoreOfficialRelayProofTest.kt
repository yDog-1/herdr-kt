package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class PinnedCoreOfficialRelayProofTest {
    @Test
    fun viewerReceivesUnansweredQueriesAndLongStrings() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(20_000) {
                    val session =
                        HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                    try {
                        val script =
                            """
                            import os, tty
                            tty.setraw(0)
                            os.write(1, b'|READY|')
                            os.read(0, 1)
                            os.write(1, b'|START|hi \x1b[31mred\x1b[0m \x1b[c\x1b]11;?\x07\x1b[6n')
                            os.write(1, b'\x1bP+q544e\x1b\\\x1b]2;title\x07 end')
                            os.write(1, b'\x1b]52;c;' + b'A' * 2000 + b'?\x07|END|')
                            os.read(0, 1)
                            """.trimIndent()
                        val terminal =
                            TerminalRunRpc.run(session, argv = Optional.Value(listOf("python3", "-c", script))).address
                        val attach = TerminalAttachRpc.attach(session, 80u, 24u, terminal)
                        val stream = assertNotNull(session.stream(attach.channel))
                        stream.readUntil("|READY|")
                        stream.write("g".encodeToByteArray())
                        val output = stream.readUntil("|END|")
                        val expected =
                            "|START|hi \u001b[31mred\u001b[0m \u001bP+q544e\u001b\\\u001b]2;title\u0007 end" +
                                "\u001b]52;c;" + "A".repeat(2000) + "?\u0007|END|"
                        assertEquals(expected, output.substring(output.indexOf("|START|")))
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    private suspend fun ChannelStream.readUntil(marker: String): String =
        withTimeout(10_000) {
            val text = StringBuilder()
            while (!text.contains(marker)) {
                when (val event = receive()) {
                    is ChannelEvent.Data -> text.append(event.bytes.decodeToString())
                    is ChannelEvent.Resize -> Unit
                    is ChannelEvent.Closed -> error("terminal closed before $marker: ${event.reason}")
                }
            }
            text.toString()
        }

    @Test
    fun noViewerPreservesQueryReplyOrder() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(20_000) {
                    val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                    try {
                        val script =
                            """
                            import os, select, tty
                            tty.setraw(0)
                            os.write(1, b'\x1b_Gi=31,s=1,v=1,a=q,t=d,f=24;AAAA\x1b\\\x1b[c\x1b[6n\x1b[5n')
                            data = b''
                            while not data.endswith(b'\x1b[0n'):
                                if not select.select([0], [], [], 5)[0]:
                                    break
                                data += os.read(0, 256)
                            os.write(1, b'\r\nREPLIES:' + data.hex().encode() + b':END\r\n')
                            os.read(0, 1)
                            """.trimIndent()
                        val terminal =
                            TerminalRunRpc.run(session, argv = Optional.Value(listOf("python3", "-c", script))).address
                        val text =
                            withTimeout(10_000) {
                                var value: String
                                do {
                                    value = TerminalReadRpc.read(session, terminal).text
                                    if (!value.contains(":END")) delay(20)
                                } while (!value.contains(":END"))
                                value
                            }
                        assertContains(text, "REPLIES:1b5b3f36323b3232631b5b313b31521b5b306e:END")
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }
}
