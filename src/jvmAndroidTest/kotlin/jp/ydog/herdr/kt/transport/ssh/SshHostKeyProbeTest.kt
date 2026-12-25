package jp.ydog.herdr.kt.transport.ssh

import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeoutException
import jp.ydog.herdr.kt.transport.ssh.resolved.openResolvedSshExec
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.sshd.common.config.keys.PublicKeyEntry
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SshHostKeyProbeTest {
    @Test
    fun returnsExactServerKeyWithoutAuthenticationAndApprovedPinControlsLaterOpens() {
        val root = Files.createTempDirectory("host-key-probe-")
        try {
            val store = InMemorySshHostKeyStore()
            var port = 0
            EmbeddedSshServer
                .start(root.resolve("first"), password = PASSWORD, immediateOutput = byteArrayOf(), observeAuthentication = true)
                .use { server ->
                    port = server.port
                    runBlocking {
                        val key = probeSshHostKey(HOST, server.port, timeout = SshOpenTimeout(5_000))
                        val fields = PublicKeyEntry.toString(server.hostPublicKey).split(' ')
                        val expectedBlob = Base64.getDecoder().decode(fields[1])
                        val expectedFingerprint =
                            "SHA256:" +
                                Base64
                                    .getEncoder()
                                    .withoutPadding()
                                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(expectedBlob))
                        assertEquals("ssh-rsa", fields[0])
                        assertEquals(fields[0], key.algorithm)
                        assertContentEquals(expectedBlob, key.blob())
                        assertEquals(expectedFingerprint, key.fingerprint)
                        server.awaitNoActiveSessions(5_000)
                        assertEquals(0, server.userAuthServiceRequests)
                        assertTrue(server.authMethods.isEmpty())
                        assertEquals(0, server.authenticationAttempts)
                        assertEquals(0, server.commandStarts)
                        assertTrue(store.keys(HOST, server.port).isEmpty())

                        store.record(HOST, server.port, key)
                        openResolvedSshExec(config(server.port, store), listOf(InetAddress.getByName(HOST)), SshOpenTimeout(5_000)).close()
                        server.awaitNoActiveSessions(5_000)
                        assertTrue(server.userAuthServiceRequests > 0)
                        assertTrue("none" in server.authMethods)
                        assertTrue(server.authenticationAttempts > 0)
                        assertEquals(1, server.commandStarts)
                    }
                }
            EmbeddedSshServer.start(root.resolve("changed"), password = PASSWORD, port = port, observeAuthentication = true).use { server ->
                assertTrue(server.hostKey != store.keys(HOST, port).single())
                runBlocking {
                    val failure =
                        assertFailsWith<SshTransportException.HostKeyRejected> {
                            openResolvedSshExec(config(port, store), listOf(InetAddress.getByName(HOST)), SshOpenTimeout(5_000))
                        }
                    assertEquals(SshTransportException.HostKeyRejected.Reason.CHANGED, failure.reason)
                    server.awaitNoActiveSessions(5_000)
                    assertEquals(0, server.userAuthServiceRequests)
                    assertTrue(server.authMethods.isEmpty())
                    assertEquals(0, server.authenticationAttempts)
                    assertEquals(0, server.commandStarts)
                }
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun deadlineClosesStalledSocket() =
        runBlocking {
            StallServer().use { server ->
                assertFailsWith<SshOpenTimeoutException> {
                    probeSshHostKey(HOST, server.port, timeout = SshOpenTimeout(500))
                }
                server.awaitClosed()
            }
        }

    @Test
    fun cancellationClosesStalledSocket() =
        runBlocking {
            StallServer().use { server ->
                val job = async { probeSshHostKey(HOST, server.port, timeout = SshOpenTimeout(10_000)) }
                withTimeout(5_000) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { server.awaitAccepted() } }
                job.cancelAndJoin()
                assertTrue(job.isCancelled)
                server.awaitClosed()
            }
        }

    @Test
    fun invalidServerHandshakeClosesSocket() =
        runBlocking {
            StallServer(invalidBanner = true).use { server ->
                assertFailsWith<SshTransportException.ConnectionFailed> {
                    probeSshHostKey(HOST, server.port, timeout = SshOpenTimeout(5_000))
                }
                server.awaitClosed()
            }
        }

    private fun config(
        port: Int,
        store: SshHostKeyStore,
    ) = SshExecConfig(HOST, "tester", SshCredentials.Password { PASSWORD.toCharArray() }, SshHostKeyVerification(store), port = port)

    private class StallServer(
        invalidBanner: Boolean = false,
    ) : AutoCloseable {
        private val listener = ServerSocket(0, 1, InetAddress.getByName(HOST))
        val port: Int = listener.localPort
        private val accepted = CompletableFuture<Unit>()
        private val closed = CompletableFuture<Unit>()
        private val worker =
            Thread {
                try {
                    listener.accept().use { socket ->
                        socket.soTimeout = 8_000
                        accepted.complete(Unit)
                        if (invalidBanner) {
                            socket.getOutputStream().write("SSH-1.0-invalid\r\n".toByteArray())
                            socket.getOutputStream().flush()
                        }
                        while (socket.getInputStream().read() != -1) { }
                        closed.complete(Unit)
                    }
                } catch (failure: Throwable) {
                    accepted.completeExceptionally(failure)
                    closed.completeExceptionally(failure)
                }
            }.apply {
                isDaemon = true
                start()
            }

        fun awaitAccepted() {
            accepted.get(5, TimeUnit.SECONDS)
        }

        fun awaitClosed() {
            closed.get(8, TimeUnit.SECONDS)
        }

        override fun close() {
            listener.close()
            worker.join(9_000)
        }
    }

    private companion object {
        const val HOST = "127.0.0.1"
        const val PASSWORD = "fixture-password"
    }
}
