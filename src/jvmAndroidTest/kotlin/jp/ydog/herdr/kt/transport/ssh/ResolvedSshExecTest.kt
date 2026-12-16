package jp.ydog.herdr.kt.transport.ssh

import jp.ydog.herdr.kt.transport.ssh.resolved.SshCredentialLease
import jp.ydog.herdr.kt.transport.ssh.resolved.SshCredentialProvider
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeoutException
import jp.ydog.herdr.kt.transport.ssh.resolved.openResolvedSshExec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ResolvedSshExecTest {
    @Test
    fun routesOnlyToSnapshotButTrustsConfiguredEndpoint() =
        withRoot { root ->
            val key = TestSshKey(root)
            val payload = byteArrayOf(4, 2)
            EmbeddedSshServer.start(root, authorizedKey = key.publicKey, immediateOutput = payload).use { server ->
                val addresses = mutableListOf(loopback)
                val store = InMemorySshHostKeyStore().apply { record(HOST, server.port, server.hostKey) }
                val config = config(server.port, store)
                val provider =
                    SshCredentialProvider {
                        addresses.clear()
                        SshCredentialLease(SshCredentials.KeyFiles(listOf(key.privateKeyPath))) {
                            Files.delete(key.privateKeyPath)
                        }
                    }
                runBlocking {
                    val transport = openResolvedSshExec(config, addresses, SshOpenTimeout(5_000), provider)
                    try {
                        server.rekey(5_000)
                        val data = ByteArray(payload.size)
                        withTimeout(5_000) {
                            var received = 0
                            while (received < data.size) {
                                val count = transport.read(data, received, data.size - received)
                                assertTrue(count > 0)
                                received += count
                            }
                        }
                        assertContentEquals(payload, data)
                        assertFalse(Files.exists(key.privateKeyPath))
                        assertEquals(listOf("'hc' 'connect'"), server.commands)
                        assertFalse(server.ptyRequested)
                    } finally {
                        transport.close()
                    }
                }
                server.awaitNoActiveSessions(5_000)
            }
        }

    @Test
    fun changedKeyIsRejectedForConfiguredHostAndPortBeforeAuthentication() =
        withRoot { root ->
            val recorded = TestSshKey(root)
            EmbeddedSshServer.start(root, password = PASSWORD).use { server ->
                val store = InMemorySshHostKeyStore().apply { record(HOST, server.port, sshHostKeyOf(recorded.publicKey)) }
                runBlocking {
                    val failure =
                        assertFailsWith<SshTransportException.HostKeyRejected> {
                            openResolvedSshExec(config(server.port, store), listOf(loopback), SshOpenTimeout(5_000))
                        }
                    assertEquals(HOST, failure.host)
                    assertEquals(server.port, failure.port)
                    assertEquals(SshTransportException.HostKeyRejected.Reason.CHANGED, failure.reason)
                    assertEquals(0, server.authenticationAttempts)
                    assertEquals(0, server.commandStarts)
                }
            }
        }

    @Test
    fun invalidCandidatesFailBeforeAcquiringCredentials() =
        runBlocking {
            val invalid =
                listOf(
                    emptyList(),
                    listOf(InetAddress.getByAddress(ByteArray(4))),
                    listOf(InetAddress.getByAddress(byteArrayOf(224.toByte(), 0, 0, 1))),
                )
            for (addresses in invalid) {
                assertFailsWith<IllegalArgumentException> {
                    openResolvedSshExec(config(22, InMemorySshHostKeyStore()), addresses, SshOpenTimeout(500)) {
                        error("credentials must not be acquired for invalid input")
                    }
                }
            }
            assertFailsWith<IllegalArgumentException> { SshOpenTimeout(0) }
            Unit
        }

    @Test
    fun providerFailuresDoNotEscapeAsDiagnostics() =
        runBlocking {
            assertRedacted {
                openResolvedSshExec(config(22, InMemorySshHostKeyStore()), listOf(loopback), SshOpenTimeout(5_000)) {
                    throw kotlinx.coroutines.CancellationException(PASSWORD)
                }
            }
        }

    @Test
    fun providerAssertionDoesNotEscapeAsDiagnostics() =
        runBlocking {
            assertRedacted {
                openResolvedSshExec(config(22, InMemorySshHostKeyStore()), listOf(loopback), SshOpenTimeout(5_000)) {
                    throw AssertionError(PASSWORD)
                }
            }
        }

    @Test
    fun configuredCredentialLoadAssertionDoesNotEscapeAsResolvedOpenDiagnostics() =
        runBlocking {
            val config = config(22, InMemorySshHostKeyStore(), SshCredentials.Password { throw AssertionError(PASSWORD) })
            assertRedacted { openResolvedSshExec(config, listOf(loopback), SshOpenTimeout(5_000)) }
        }

    @Test
    fun releaseErrorPreventsOpeningWithoutDisclosingCallbackDiagnostics() =
        runBlocking {
            assertRedacted {
                openResolvedSshExec(config(22, InMemorySshHostKeyStore()), listOf(loopback), SshOpenTimeout(5_000)) {
                    SshCredentialLease(SshCredentials.Password { PASSWORD.toCharArray() }) { throw InternalError(PASSWORD) }
                }
            }
        }

    @Test
    fun nullLeaseFromJavaDoesNotFallBackToConfiguredCredentials() =
        runBlocking {
            val usedFallback = AtomicBoolean()
            val fallback =
                SshCredentials.Password {
                    usedFallback.set(true)
                    error(PASSWORD)
                }
            val type = SshCredentialProvider::class.java
            val provider = type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, _, _ -> null })
            val config = config(22, InMemorySshHostKeyStore(), fallback)
            assertRedacted { openResolvedSshExec(config, listOf(loopback), SshOpenTimeout(5_000), provider) }
            assertFalse(usedFallback.get())
        }

    private inline fun assertRedacted(open: () -> SshExecTransport) {
        val failure = assertFailsWith<SshTransportException.AuthenticationFailed> { open().close() }
        assertTrue(generateSequence(failure.cause) { it.cause }.all { it is SshTransportException.AuthenticationFailed })
        assertFalse(PASSWORD in failure.stackTraceToString())
    }

    @Test
    fun failedKeyLoadStillReleasesTheLease() =
        withRoot { root ->
            val path = Files.createFile(root.resolve("synthetic-invalid-key"))
            val credentials = SshCredentials.KeyFiles(listOf(path))
            runBlocking {
                val failure =
                    assertFailsWith<SshTransportException.AuthenticationFailed> {
                        openResolvedSshExec(config(22, InMemorySshHostKeyStore()), listOf(loopback), SshOpenTimeout(5_000)) {
                            SshCredentialLease(credentials) { Files.delete(path) }
                        }
                    }
                assertFalse(path.toString() in failure.stackTraceToString())
                assertFalse(Files.exists(path))
            }
        }

    @Test
    fun timeoutWhileLoadingDoesNotReleaseKeyFilesEarly() = holdsCredentialLease(cancel = false)

    @Test
    fun cancellationWhileLoadingDoesNotReleaseKeyFilesEarly() = holdsCredentialLease(cancel = true)

    @Test
    fun occupiedSlotRejectsBeforeAcquiringCredentialsAndIsReusableAfterCleanup() =
        withRoot { root ->
            val acquired = CompletableDeferred<Unit>()
            val finishAcquire = CountDownLatch(1)
            val releasing = CompletableDeferred<Unit>()
            val finishRelease = CountDownLatch(1)
            val released = CompletableDeferred<Unit>()
            val loadedAbandonedLease = AtomicBoolean()
            val provider =
                SshCredentialProvider {
                    acquired.complete(Unit)
                    check(finishAcquire.await(10, TimeUnit.SECONDS))
                    SshCredentialLease(
                        SshCredentials.Password {
                            loadedAbandonedLease.set(true)
                            PASSWORD.toCharArray()
                        },
                    ) {
                        releasing.complete(Unit)
                        check(finishRelease.await(10, TimeUnit.SECONDS))
                        released.complete(Unit)
                    }
                }
            ResolvedSshOpens(1).use { opens ->
                EmbeddedSshServer.start(root, password = PASSWORD, immediateOutput = byteArrayOf()).use { server ->
                    val store = InMemorySshHostKeyStore().apply { record(HOST, server.port, server.hostKey) }
                    val config = config(server.port, store)
                    runBlocking {
                        suspend fun open(
                            timeoutMillis: Int,
                            supplied: SshCredentialProvider? = null,
                        ) = SshExecTransport.openResolved(
                            config,
                            ResolvedSshRoute(listOf(loopback), SshOpenBudget(SshOpenTimeout(timeoutMillis))),
                            supplied,
                            opens,
                        )

                        suspend fun assertBusy() {
                            assertFailsWith<SshTransportException.LimitExceeded> {
                                open(5_000) { error("rejected admission invoked its provider") }.close()
                            }
                        }
                        val first = async { runCatching { open(1_000, provider).close() } }
                        try {
                            withTimeout(5_000) { acquired.await() }
                            assertTrue(withTimeout(5_000) { first.await() }.exceptionOrNull() is SshOpenTimeoutException)
                            assertBusy()
                            assertFalse(releasing.isCompleted)
                            finishAcquire.countDown()
                            withTimeout(5_000) { releasing.await() }
                            assertBusy()
                            assertEquals(0, server.authenticationAttempts)
                        } finally {
                            finishAcquire.countDown()
                            finishRelease.countDown()
                        }
                        withTimeout(5_000) { released.await() }
                        assertFalse(loadedAbandonedLease.get())
                        withTimeout(5_000) {
                            while (true) {
                                try {
                                    open(5_000).close()
                                    break
                                } catch (_: SshTransportException.LimitExceeded) {
                                    delay(10)
                                }
                            }
                        }
                        assertEquals(1, server.commandStarts)
                    }
                }
            }
        }

    @Test
    fun deadlineClosesAnOpenedTransportBeforeItsCallerCanTakeOwnership() =
        withRoot { root ->
            EmbeddedSshServer.start(root, password = PASSWORD, immediateOutput = byteArrayOf()).use { server ->
                val store = InMemorySshHostKeyStore().apply { record(HOST, server.port, server.hostKey) }
                val pending = LinkedBlockingQueue<Runnable>()
                val dispatcher =
                    object : CoroutineDispatcher() {
                        override fun dispatch(
                            context: CoroutineContext,
                            block: Runnable,
                        ) {
                            pending.add(block)
                        }
                    }
                runBlocking {
                    val open =
                        async(dispatcher, start = CoroutineStart.UNDISPATCHED) {
                            runCatching {
                                openResolvedSshExec(config(server.port, store), listOf(loopback), SshOpenTimeout(3_000)).close()
                            }
                        }
                    val delivery = pending.poll(5, TimeUnit.SECONDS)
                    try {
                        assertNotNull(delivery)
                        assertEquals(1, server.commandStarts)
                        assertEquals(1, server.activeSessions())
                        server.awaitNoActiveSessions(5_000)
                    } finally {
                        if (delivery == null) open.cancel()
                        (delivery ?: pending.poll(5, TimeUnit.SECONDS))?.run()
                    }
                    assertTrue(open.await().exceptionOrNull() is SshOpenTimeoutException)
                }
            }
        }

    @Test
    fun dispatcherFailureClosesTheUnclaimedTransportWithoutRetryingDelivery() =
        withRoot { root ->
            EmbeddedSshServer.start(root, password = PASSWORD, immediateOutput = byteArrayOf()).use { server ->
                val store = InMemorySshHostKeyStore().apply { record(HOST, server.port, server.hostKey) }
                val pending = LinkedBlockingQueue<Runnable>()
                val dispatcher =
                    object : CoroutineDispatcher() {
                        override fun dispatch(
                            context: CoroutineContext,
                            block: Runnable,
                        ) {
                            pending.add(block)
                            throw IllegalStateException("synthetic dispatcher failure")
                        }
                    }
                runBlocking {
                    val open =
                        async(dispatcher, start = CoroutineStart.UNDISPATCHED) {
                            runCatching {
                                openResolvedSshExec(config(server.port, store), listOf(loopback), SshOpenTimeout(30_000)).close()
                            }
                        }
                    val delivery = pending.poll(5, TimeUnit.SECONDS)
                    try {
                        assertNotNull(delivery)
                        assertEquals(1, server.commandStarts)
                        server.awaitNoActiveSessions(5_000)
                    } finally {
                        if (delivery == null) open.cancel()
                        (delivery ?: pending.poll(5, TimeUnit.SECONDS))?.run()
                    }
                    val failure = open.await().exceptionOrNull()
                    assertTrue(failure is SshTransportException.ConnectionFailed)
                    assertFalse("synthetic dispatcher failure" in failure.stackTraceToString())
                    assertTrue(pending.isEmpty())
                }
            }
        }

    private fun holdsCredentialLease(cancel: Boolean) =
        withRoot { root ->
            val key = TestSshKey(root)
            val secondKey = Files.copy(key.privateKeyPath, root.resolve("second_key"))
            val supplierCalls = AtomicInteger()
            val loading = CompletableDeferred<Unit>()
            val proceed = CountDownLatch(1)
            val released = CompletableDeferred<Unit>()
            val credentials =
                SshCredentials.KeyFiles(listOf(key.privateKeyPath, secondKey)) {
                    supplierCalls.incrementAndGet()
                    loading.complete(Unit)
                    check(proceed.await(10, TimeUnit.SECONDS))
                    byteArrayOf()
                }
            val provider =
                SshCredentialProvider {
                    SshCredentialLease(credentials) {
                        Files.delete(key.privateKeyPath)
                        Files.delete(secondKey)
                        released.complete(Unit)
                    }
                }
            EmbeddedSshServer.start(root, authorizedKey = key.publicKey, immediateOutput = byteArrayOf()).use { server ->
                val store = InMemorySshHostKeyStore().apply { record(HOST, server.port, server.hostKey) }
                val timeout = SshOpenTimeout(if (cancel) 5_000 else 1_000)
                runBlocking {
                    val open =
                        async {
                            runCatching {
                                openResolvedSshExec(config(server.port, store), listOf(loopback), timeout, provider).close()
                            }
                        }
                    try {
                        withTimeout(5_000) { loading.await() }
                        if (cancel) {
                            withTimeout(5_000) { open.cancelAndJoin() }
                            assertTrue(open.isCancelled)
                        } else {
                            val failure = withTimeout(5_000) { open.await() }.exceptionOrNull()
                            assertNotNull(failure as? SshOpenTimeoutException)
                            assertEquals(timeout.millis, failure.timeout.millis)
                        }
                        assertTrue(Files.exists(key.privateKeyPath))
                        assertFalse(released.isCompleted)
                    } finally {
                        proceed.countDown()
                        withTimeout(5_000) { released.await() }
                    }
                }
                assertFalse(Files.exists(key.privateKeyPath))
                assertFalse(Files.exists(secondKey))
                assertEquals(1, supplierCalls.get())
                assertEquals(0, server.authenticationAttempts)
                assertEquals(0, server.commandStarts)
            }
        }

    private fun config(
        port: Int,
        store: SshHostKeyStore,
        credentials: SshCredentials = SshCredentials.Password { PASSWORD.toCharArray() },
    ) = SshExecConfig(HOST, "tester", credentials, SshHostKeyVerification(store), port = port)

    private fun withRoot(block: (Path) -> Unit) {
        val root = Files.createTempDirectory("herdr-resolved-ssh-")
        try {
            block(root)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private companion object {
        const val HOST = "saved-host.invalid"
        const val PASSWORD = "fixture-password"
        val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    }
}
