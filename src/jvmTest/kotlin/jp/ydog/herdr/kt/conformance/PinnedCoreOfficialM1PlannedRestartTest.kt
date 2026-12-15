package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerRestartRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreOfficialM1PlannedRestartTest {
    @Test
    fun typedRestartAttachAndReadPreserveLiveTerminal() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(20_000) {
                    val transport = core.connectTransport()
                    val before = HerdrSession.connect(transport, framed = true)
                    val address: String
                    val pid: OptionalNullable<UInt>
                    val oldCore: UInt
                    try {
                        val script =
                            "printf 'one\\ntwo\\n'; while [ ! -f '${core.scratch}/go' ]; " +
                                "do sleep 0.02; done; echo three; sleep 100"
                        address = TerminalRunRpc.run(before, argv = Optional.Value(listOf("sh", "-c", script))).address
                        while (!TerminalReadRpc.read(before, address).text.contains("one\ntwo")) delay(25)
                        val original = TerminalGetRpc.get(before, address)
                        assertEquals(address, original.address)
                        assertEquals("live", original.state)
                        pid = original.pid
                        assertTrue(pid is OptionalNullable.Value)
                        oldCore = ServerStatusRpc.status(before).pid
                        assertTrue(ServerRestartRpc.restart(before).stopped)
                        transport.awaitExit()
                    } finally {
                        before.close()
                    }
                    core.touch("go")
                    val after = HerdrSession.connect(core.connectTransport(), framed = true)
                    try {
                        assertNotEquals(oldCore, ServerStatusRpc.status(after).pid)
                        val record = TerminalGetRpc.get(after, address)
                        assertEquals(address, record.address)
                        assertEquals("live", record.state)
                        assertEquals("exact", record.screen)
                        assertEquals(pid, record.pid)
                        var text: String
                        do {
                            text = TerminalReadRpc.read(after, address).text
                            if (!text.contains("one\ntwo\nthree")) delay(25)
                        } while (!text.contains("one\ntwo\nthree"))
                        assertEquals(1, "one".toRegex().findAll(text).count())
                        val attached = TerminalAttachRpc.attach(after, 80u, 24u, address)
                        assertEquals(address, attached.terminal.address)
                        val stream = assertNotNull(after.stream(attached.channel))
                        val paint = StringBuilder()
                        while (!paint.contains("three")) {
                            when (val event = stream.receive()) {
                                is ChannelEvent.Data -> paint.append(event.bytes.decodeToString())
                                is ChannelEvent.Resize -> Unit
                                is ChannelEvent.Closed -> error("attach closed: ${event.reason}")
                            }
                        }
                        assertTrue(paint.contains("one"))
                        assertTrue(paint.contains("two"))
                    } finally {
                        after.close()
                    }
                }
            }
        }
}
