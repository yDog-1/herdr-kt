package jp.ydog.herdr.kt.transport.ssh

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SshByteStreamCloseRaceTest {
    @Test
    fun completedWriteLeavesBufferedReplyReadableAfterFullChannelClose() =
        runBlocking {
            val channel = ClosingChannel()
            val request = "request\n".toByteArray()
            val reply = "complete reply\n".toByteArray()
            val received = ByteArrayOutputStream()
            var writes = 0
            val output =
                object : OutputStream() {
                    override fun write(value: Int) {
                        received.write(value)
                    }

                    override fun write(
                        bytes: ByteArray,
                        offset: Int,
                        length: Int,
                    ) {
                        writes++
                        received.write(bytes, offset, length)
                    }

                    override fun flush() {
                        assertContentEquals(request, received.toByteArray())
                        channel.eof = true
                        assertTrue(channel.isEOF)
                        assertFalse(channel.isClosed)
                        channel.closed = true
                    }
                }
            val config =
                SshExecConfig(
                    host = "localhost",
                    user = "tester",
                    credentials =
                        SshCredentials.KeyFiles(
                            listOf(
                                java.nio.file.Paths
                                    .get("unused"),
                            ),
                        ),
                    hostKeys = SshHostKeyVerification(InMemorySshHostKeyStore()),
                )
            val stream =
                SshByteStream(
                    config,
                    JSch().getSession("tester", "localhost", 22),
                    channel,
                    ByteArrayInputStream(reply),
                    output,
                    checkWorkerBeforeWrite = true,
                )
            try {
                withTimeout(5_000) {
                    assertEquals(request.size, stream.write(request, 0, request.size))
                    assertTrue(channel.isEOF)
                    assertTrue(channel.isClosed)
                    val buffer = ByteArray(reply.size)
                    assertEquals(reply.size, stream.read(buffer, 0, buffer.size))
                    assertContentEquals(reply, buffer)
                    assertEquals(-1, stream.read(buffer, 0, buffer.size))
                    assertFailsWith<SshTransportException.SessionClosed> { stream.write(request, 0, request.size) }
                    assertEquals(1, writes)
                    assertContentEquals(request, received.toByteArray())
                }
            } finally {
                stream.close()
            }
        }

    private class ClosingChannel : ChannelExec() {
        @Volatile var eof = false

        @Volatile var closed = false

        override fun isEOF(): Boolean = eof

        override fun isClosed(): Boolean = closed
    }
}
