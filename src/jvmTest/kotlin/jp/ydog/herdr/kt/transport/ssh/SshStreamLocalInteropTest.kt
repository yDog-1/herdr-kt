package jp.ydog.herdr.kt.transport.ssh

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.resolved.SshCredentialLease
import jp.ydog.herdr.kt.transport.ssh.resolved.SshCredentialProvider
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeoutException
import jp.ydog.herdr.kt.transport.ssh.resolved.openResolvedSshStreamLocal
import jp.ydog.herdr.kt.transport.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetAddress
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SshStreamLocalInteropTest {
    @Test
    fun binaryTrafficAndRemoteEofWithoutExec() =
        withServer { server ->
            val socket = server.root.resolve("socket 日本語 with spaces.sock")
            ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { listener ->
                listener.bind(UnixDomainSocketAddress.of(socket))
                runBlocking {
                    val request = byteArrayOf(0, 1, 127, -128, -1, 10, 13)
                    val response = byteArrayOf(-1, 0, -128, 42, 10)
                    val accepted = AtomicReference<SocketChannel>()
                    val transport =
                        try {
                            open(server, socket.toString())
                        } catch (failure: Exception) {
                            throw AssertionError("streamlocal open failed: ${server.log}", failure)
                        }
                    val peer =
                        async(Dispatchers.IO) {
                            acceptTracked(listener, accepted).use { connection ->
                                val received = ByteBuffer.allocate(request.size)
                                while (received.hasRemaining()) check(connection.read(received) > 0)
                                assertContentEquals(request, received.array())
                                val output = ByteBuffer.wrap(response)
                                while (output.hasRemaining()) connection.write(output)
                                connection.shutdownOutput()
                            }
                        }
                    try {
                        withTimeout(DEADLINE) {
                            transport.writeFully(request)
                            val received = ByteArray(response.size)
                            var offset = 0
                            while (offset < received.size) {
                                val count = transport.read(received, offset, received.size - offset)
                                assertTrue(count > 0)
                                offset += count
                            }
                            assertContentEquals(response, received)
                            assertEquals(-1, transport.read(ByteArray(1)))
                            peer.await()
                        }
                    } finally {
                        listener.close()
                        accepted.getAndSet(null)?.close()
                        transport.close()
                        transport.close()
                    }
                }
            }
            server.awaitNoSessions()
            assertFalse(server.log.contains("Starting session"), server.log)
        }

    @Test
    fun receivesBytesAndEofWithoutWriting() =
        withServer { server ->
            val socket = server.root.resolve("greeting.sock")
            ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { listener ->
                listener.bind(UnixDomainSocketAddress.of(socket))
                runBlocking {
                    val accepted = AtomicReference<SocketChannel>()
                    var transport: ByteStreamTransport? = null
                    try {
                        val peer =
                            async(Dispatchers.IO) {
                                acceptTracked(listener, accepted).use { connection ->
                                    val bytes = ByteBuffer.wrap(byteArrayOf(0, -1, 42))
                                    while (bytes.hasRemaining()) connection.write(bytes)
                                    connection.shutdownOutput()
                                }
                            }
                        val opened = open(server, socket.toString())
                        transport = opened
                        withTimeout(DEADLINE) {
                            val received = ByteArray(3)
                            var offset = 0
                            while (offset < received.size) {
                                val count = opened.read(received, offset, received.size - offset)
                                assertTrue(count > 0)
                                offset += count
                            }
                            assertContentEquals(byteArrayOf(0, -1, 42), received)
                            assertEquals(-1, opened.read(ByteArray(1)))
                            peer.await()
                        }
                    } finally {
                        listener.close()
                        accepted.getAndSet(null)?.close()
                        transport?.close()
                    }
                }
            }
            server.awaitNoSessions()
        }

    @Test
    fun missingPathAndDeniedForwardingFailWithoutExec() {
        for (allowed in listOf(true, false)) {
            StreamLocalSshd.start(allowed).use { server ->
                val socket = server.root.resolve("target socket.sock")
                ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { listener ->
                    if (!allowed) listener.bind(UnixDomainSocketAddress.of(socket))
                    runBlocking {
                        assertFailsWith<SshTransportException.ConnectionFailed> { open(server, socket.toString()) }
                    }
                }
                server.awaitNoSessions()
                assertFalse(server.log.contains("Starting session"), server.log)
            }
        }
    }

    @Test
    fun hostKeyAndAuthenticationAreStillEnforced() =
        withServer { server ->
            runBlocking {
                val unknown = SshHostKeyVerification(InMemorySshHostKeyStore())
                val rejected =
                    assertFailsWith<SshTransportException.HostKeyRejected> {
                        open(server, server.root.resolve("unused.sock").toString(), unknown)
                    }
                assertEquals(SshTransportException.HostKeyRejected.Reason.UNKNOWN, rejected.reason)
                assertFailsWith<SshTransportException.AuthenticationFailed> {
                    open(
                        server,
                        server.root.resolve("unused.sock").toString(),
                        credentials = SshCredentials.KeyFiles(listOf(server.unauthorizedKey)),
                    )
                }
            }
            server.awaitNoSessions()
            assertFalse(server.log.contains("Starting session"), server.log)
        }

    @Test
    fun cancelledReadClosesConnectionAndReleasesSession() =
        withServer { server ->
            val socket = server.root.resolve("idle.sock")
            ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { listener ->
                listener.bind(UnixDomainSocketAddress.of(socket))
                runBlocking {
                    val accepted = AtomicReference<SocketChannel>()
                    val transport = open(server, socket.toString())
                    val peer =
                        async(Dispatchers.IO) {
                            acceptTracked(listener, accepted).use { connection ->
                                connection.read(ByteBuffer.allocate(1))
                            }
                        }
                    try {
                        assertFailsWith<TimeoutCancellationException> {
                            withTimeout(500) { transport.read(ByteArray(1)) }
                        }
                        assertEquals(-1, withTimeout(DEADLINE) { peer.await() })
                    } finally {
                        listener.close()
                        accepted.getAndSet(null)?.close()
                        transport.close()
                    }
                }
            }
            server.awaitNoSessions()
        }

    @Test
    fun timedOutOpenReleasesLateCredentials() =
        withServer { server ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val cleaned = CountDownLatch(1)
            val provider =
                SshCredentialProvider {
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    SshCredentialLease(SshCredentials.KeyFiles(listOf(server.clientKey))) { cleaned.countDown() }
                }
            try {
                runBlocking {
                    val config =
                        SshStreamLocalConfig(
                            server.host,
                            server.user,
                            SshCredentials.KeyFiles(listOf(server.clientKey)),
                            server.trusted(),
                            server.root.resolve("unused.sock").toString(),
                            port = server.port,
                        )
                    assertFailsWith<SshOpenTimeoutException> {
                        openResolvedSshStreamLocal(
                            config,
                            listOf(InetAddress.getByName("127.0.0.1")),
                            SshOpenTimeout(500),
                            provider,
                        )
                    }
                }
                assertEquals(0L, entered.count, "credential provider must actually have started")
            } finally {
                release.countDown()
            }
            assertTrue(cleaned.await(10, TimeUnit.SECONDS), "late credential lease was not released")
            server.awaitNoSessions()
            assertFalse(server.log.contains("Starting session"), server.log)
        }

    private fun acceptTracked(
        listener: ServerSocketChannel,
        accepted: AtomicReference<SocketChannel>,
    ): SocketChannel {
        val connection = listener.accept()
        accepted.set(connection)
        if (!listener.isOpen) accepted.getAndSet(null)?.close()
        return connection
    }

    private suspend fun open(
        server: StreamLocalSshd,
        path: String,
        hostKeys: SshHostKeyVerification = server.trusted(),
        credentials: SshCredentials = SshCredentials.KeyFiles(listOf(server.clientKey)),
    ): ByteStreamTransport =
        withTimeout(DEADLINE) {
            openResolvedSshStreamLocal(
                SshStreamLocalConfig(server.host, server.user, credentials, hostKeys, path, port = server.port),
                listOf(InetAddress.getByName("127.0.0.1")),
                SshOpenTimeout(10_000),
            )
        }

    private fun withServer(block: (StreamLocalSshd) -> Unit) {
        StreamLocalSshd.start().use(block)
    }

    private companion object {
        const val DEADLINE = 15_000L
    }
}
