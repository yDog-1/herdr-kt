package jp.ydog.herdr.kt.transport.ssh

import com.jcraft.jsch.JSch
import jp.ydog.herdr.kt.transport.ssh.resolved.SshCredentialLease
import jp.ydog.herdr.kt.transport.ssh.resolved.SshCredentialProvider
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ResolvedSshIdentityTest {
    @Test
    fun authenticatedTransportHasNoIdentitiesAndCanRekey() =
        withServer { fixture ->
            val transport = fixture.open()
            try {
                assertEquals(0, fixture.identityCount(), "identities retained before transport close")
                fixture.server.rekey(WAIT_MILLIS)
                val output = ByteArray(payload.size)
                withTimeout(WAIT_MILLIS) {
                    var received = 0
                    while (received < output.size) {
                        val count = transport.read(output, received, output.size - received)
                        assertTrue(count > 0)
                        received += count
                    }
                }
                assertContentEquals(payload, output)
                assertEquals(listOf("'hc' 'connect'"), fixture.server.commands)
                assertFalse(fixture.server.ptyRequested)
            } finally {
                transport.close()
            }
        }

    @Test
    fun authenticationRejectionLeavesNoIdentities() =
        withServer(acceptKey = false) { fixture ->
            assertFailsWith<SshTransportException.AuthenticationFailed> { fixture.open().close() }
            assertTrue(fixture.server.authenticationAttempts > 0)
            assertEquals(0, fixture.server.commandStarts)
            assertEquals(0, fixture.identityCount(), "identities retained after authentication rejection")
        }

    @Test
    fun partialLoadLeavesNoIdentities() =
        withServer { fixture ->
            val missing = fixture.key.privateKeyPath.resolveSibling("missing-key")
            val credentials = SshCredentials.KeyFiles(listOf(fixture.key.privateKeyPath, missing))
            val countAtRelease = CompletableDeferred<Int>()
            val failure =
                assertFailsWith<SshTransportException.AuthenticationFailed> {
                    fixture.open { SshCredentialLease(credentials) { countAtRelease.complete(fixture.identityCount()) } }.close()
                }
            assertFalse(missing.toString() in failure.stackTraceToString())
            assertEquals(1, withTimeout(WAIT_MILLIS) { countAtRelease.await() })
            assertEquals(0, fixture.server.authenticationAttempts)
            assertEquals(0, fixture.identityCount(), "identities retained after partial credential load")
        }

    @Test
    fun releaseFailureLeavesNoIdentities() =
        withServer { fixture ->
            val countAtRelease = CompletableDeferred<Int>()
            val failure =
                assertFailsWith<SshTransportException.AuthenticationFailed> {
                    fixture
                        .open {
                            SshCredentialLease(fixture.credentials) {
                                countAtRelease.complete(fixture.identityCount())
                                error("synthetic release failure")
                            }
                        }.close()
                }
            assertFalse("synthetic release failure" in failure.stackTraceToString())
            assertEquals(1, withTimeout(WAIT_MILLIS) { countAtRelease.await() })
            assertEquals(0, fixture.server.authenticationAttempts)
            assertEquals(0, fixture.identityCount(), "identities retained after credential release failed")
        }

    @Test
    fun timeoutDuringPartialLoadLeavesNoIdentitiesWhenWorkerSettles() = abortDuringPartialLoad(cancel = false)

    @Test
    fun cancellationDuringPartialLoadLeavesNoIdentitiesWhenWorkerSettles() = abortDuringPartialLoad(cancel = true)

    private fun abortDuringPartialLoad(cancel: Boolean) =
        withServer { fixture ->
            val path = fixture.key.privateKeyPath
            val second = Files.copy(path, path.resolveSibling("second-key"))
            val loadingSecond = CompletableDeferred<Unit>()
            val finishLoad = CountDownLatch(1)
            val released = CompletableDeferred<Unit>()
            var supplierCalls = 0
            val credentials =
                SshCredentials.KeyFiles(listOf(path, second)) {
                    if (++supplierCalls == 2) {
                        loadingSecond.complete(Unit)
                        check(finishLoad.await(WAIT_MILLIS * 2, TimeUnit.MILLISECONDS))
                    }
                    byteArrayOf()
                }
            val timeoutMillis = if (cancel) WAIT_MILLIS.toInt() else 2_000
            val provider = SshCredentialProvider { SshCredentialLease(credentials) { released.complete(Unit) } }
            coroutineScope {
                val open = async { runCatching { fixture.open(timeoutMillis, provider).close() } }
                try {
                    withTimeout(WAIT_MILLIS) { loadingSecond.await() }
                    assertEquals(1, fixture.identityCount(), "first identity must be loaded before abort")
                    if (cancel) {
                        withTimeout(WAIT_MILLIS) { open.cancelAndJoin() }
                        assertTrue(open.isCancelled)
                    } else {
                        val failure = withTimeout(WAIT_MILLIS) { open.await() }.exceptionOrNull()
                        assertTrue(failure is SshOpenTimeoutException)
                        assertEquals(timeoutMillis, failure.timeout.millis)
                    }
                    assertFalse(released.isCompleted)
                    assertEquals(1, fixture.identityCount(), "the setup worker still owns the loaded identity")
                } finally {
                    finishLoad.countDown()
                    fixture.awaitSetupSlotReuse()
                }
            }
            assertTrue(released.isCompleted)
            assertEquals(0, fixture.server.authenticationAttempts)
            assertEquals(0, fixture.server.commandStarts)
            assertEquals(0, fixture.identityCount(), "identities retained after aborted setup settled")
        }

    private fun withServer(
        acceptKey: Boolean = true,
        test: suspend (Fixture) -> Unit,
    ) {
        val root = Files.createTempDirectory("herdr-ssh-identities-")
        try {
            val key = TestSshKey(root)
            val authorizedKey = if (acceptKey) key.publicKey else TestSshKey(Files.createDirectory(root.resolve("other"))).publicKey
            EmbeddedSshServer.start(root, authorizedKey = authorizedKey, immediateOutput = payload).use { server ->
                ResolvedSshOpens(1).use { opens ->
                    runBlocking { test(Fixture(key, server, opens)) }
                }
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private class Fixture(
        val key: TestSshKey,
        val server: EmbeddedSshServer,
        private val opens: ResolvedSshOpens,
    ) {
        private val jsch = JSch()
        val credentials = SshCredentials.KeyFiles(listOf(key.privateKeyPath))
        private val config =
            SshExecConfig(
                HOST,
                "tester",
                credentials,
                SshHostKeyVerification(InMemorySshHostKeyStore().apply { record(HOST, server.port, server.hostKey) }),
                port = server.port,
            )

        fun identityCount(): Int = jsch.identityRepository.identities.size

        suspend fun open(
            timeoutMillis: Int = WAIT_MILLIS.toInt(),
            provider: SshCredentialProvider? = null,
        ): SshExecTransport = SshExecTransport.openResolved(config, route(timeoutMillis), provider, opens, newJsch = { jsch })

        suspend fun awaitSetupSlotReuse() {
            val reuse = SshTransportException.ConnectionFailed(null)
            withTimeout(WAIT_MILLIS) {
                while (true) {
                    try {
                        opens.open(route(WAIT_MILLIS.toInt())) { throw reuse }.close()
                        error("settlement probe should have failed")
                    } catch (_: SshTransportException.LimitExceeded) {
                        delay(10)
                    } catch (failure: SshTransportException.ConnectionFailed) {
                        assertTrue(failure === reuse)
                        break
                    }
                }
            }
        }

        private fun route(timeoutMillis: Int) = ResolvedSshRoute(listOf(loopback), SshOpenBudget(SshOpenTimeout(timeoutMillis)))
    }

    private companion object {
        const val HOST = "saved-host.invalid"
        const val WAIT_MILLIS = 5_000L
        val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val payload = byteArrayOf(4, 2)
    }
}
