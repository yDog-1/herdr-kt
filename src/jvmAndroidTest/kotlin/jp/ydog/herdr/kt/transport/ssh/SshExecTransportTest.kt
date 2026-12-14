package jp.ydog.herdr.kt.transport.ssh

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.Logger
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.Fixture
import jp.ydog.herdr.kt.transport.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.sshd.common.config.keys.PublicKeyEntry
import org.apache.sshd.common.config.keys.PublicKeyEntryResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

class SshExecTransportTest {
    @Test
    fun carriesProtocolBytesAndKeepsStandardErrorOutOfTheStream() =
        sshTest("protocol") { env ->
            val transport = SshExecTransport.open(env.config())
            try {
                val startup = ByteArray(3)
                env.readExactly(transport, startup)
                assertContentEquals(byteArrayOf(0, 0xff.toByte(), 10), startup)

                withTimeout(DEADLINE_MILLIS) { transport.writeFully(byteArrayOf(1, 2, 3)) }

                val echoed = ByteArray(3)
                env.readExactly(transport, echoed)
                assertContentEquals(byteArrayOf(1, 2, 3), echoed)

                awaitDiagnostics(transport, "remote-diagnostic")
                assertTrue("remote-diagnostic" in transport.stderrTail().decodeToString())
                assertTrue(
                    transport.stderrTail().none { it == 1.toByte() || it == 2.toByte() || it == 3.toByte() },
                    "standard error must not carry protocol bytes",
                )
            } finally {
                transport.close()
            }
            awaitNoConnectThread(env.host)
        }

    @Test
    fun rejectsUnknownHostKeyBeforeAuthenticatingByDefault() =
        sshTest("exit") { env ->
            val store = InMemorySshHostKeyStore()

            val failure =
                assertFailsWithSuspend<SshTransportException.HostKeyRejected> {
                    SshExecTransport.open(env.config(verification = SshHostKeyVerification(store)))
                }

            assertEquals(SshTransportException.HostKeyRejected.Reason.UNKNOWN, failure.reason)
            assertEquals(env.server.hostKey.fingerprint, failure.fingerprint)
            assertEquals(0, env.server.authenticationAttempts)
            assertEquals(0, env.server.commandStarts)
            assertTrue(store.keys(env.host, env.port).isEmpty())
        }

    @Test
    fun registersAFirstUseHostKeyAndAcceptsItLater() =
        sshTest("protocol") { env ->
            val store = InMemorySshHostKeyStore()
            val first =
                SshExecTransport.open(
                    env.config(
                        verification = SshHostKeyVerification(store, UnknownHostKeyPolicy.REGISTER_ON_FIRST_USE),
                    ),
                )
            try {
                assertEquals(1, withTimeout(DEADLINE_MILLIS) { first.read(ByteArray(1)) })
                assertEquals(env.server.hostKey, store.keys(env.host, env.port).single())
            } finally {
                first.close()
            }

            val second = SshExecTransport.open(env.config(verification = SshHostKeyVerification(store)))
            try {
                assertEquals(1, withTimeout(DEADLINE_MILLIS) { second.read(ByteArray(1)) })
            } finally {
                second.close()
            }
        }

    @Test
    fun rejectsAChangedHostKeyEvenWhenFirstUseRegistrationIsAllowed() =
        sshTest("exit") { env ->
            val store = InMemorySshHostKeyStore()
            store.record(env.host, env.port, sshHostKeyOf(env.other.publicKey))

            val failure =
                assertFailsWithSuspend<SshTransportException.HostKeyRejected> {
                    SshExecTransport.open(
                        env.config(
                            verification = SshHostKeyVerification(store, UnknownHostKeyPolicy.REGISTER_ON_FIRST_USE),
                        ),
                    )
                }

            assertEquals(SshTransportException.HostKeyRejected.Reason.CHANGED, failure.reason)
            assertEquals(env.server.hostKey.fingerprint, failure.fingerprint)
            assertEquals(0, env.server.authenticationAttempts)
        }

    @Test
    fun reportsPasswordSupplierFailureWithoutCredentialDetails() =
        sshTest("exit", password = SERVER_PASSWORD) { env ->
            assertCredentialLoadFailure(env, SshCredentials.Password { failCredentialSupplier() })
        }

    @Test
    fun reportsPassphraseSupplierFailureWithoutCredentialDetails() =
        sshTest("exit") { env ->
            val credentials = SshCredentials.KeyFiles(listOf(env.user.privateKeyPath)) { failCredentialSupplier() }
            assertCredentialLoadFailure(env, credentials)
        }

    @Test
    fun reportsMissingKeyFileWithoutExposingItsPath() =
        sshTest("exit") { env ->
            val credentials = SshCredentials.KeyFiles(listOf(env.root.resolve(CREDENTIAL_LOAD_MARKER)))
            assertCredentialLoadFailure(env, credentials)
        }

    @Test
    fun preservesCancellationFromACredentialSupplier() =
        sshTest("exit", password = SERVER_PASSWORD) { env ->
            val credentials = SshCredentials.Password { throw CancellationException() }
            val failure =
                assertFailsWithSuspend<CancellationException> {
                    withTimeout(DEADLINE_MILLIS) { SshExecTransport.open(env.config(credentials = credentials)).close() }
                }
            assertEquals(CancellationException::class, failure::class)
            assertEquals(0, env.server.authenticationAttempts)
        }

    @Test
    fun doesNotTranslateErrorsFromACredentialSupplier() =
        sshTest("exit", password = SERVER_PASSWORD) { env ->
            val credentials = SshCredentials.Password { throw LinkageError() }
            assertFailsWithSuspend<LinkageError> {
                withTimeout(DEADLINE_MILLIS) { SshExecTransport.open(env.config(credentials = credentials)).close() }
            }
            assertEquals(0, env.server.authenticationAttempts)
        }

    @Test
    fun rejectsAWrongPasswordWithoutLeakingCredentials() =
        sshTest("exit", password = SERVER_PASSWORD) { env ->
            val wrong = "wrong-password-canary-8c1"
            val failure =
                assertFailsWithSuspend<SshTransportException.AuthenticationFailed> {
                    SshExecTransport.open(
                        env.config(credentials = SshCredentials.Password { wrong.toCharArray() }),
                    )
                }

            val text = flatten(failure) + env.config().toString()
            assertTrue(wrong !in text, "the rejected password reached the exception")
            assertTrue(SERVER_PASSWORD !in text, "the server password reached the exception")
            assertTrue(env.server.authenticationAttempts > 0)
            assertEquals(0, env.server.commandStarts)
        }

    @Test
    fun passwordAuthenticationDoesNotExposeCredentialsInJschLogsOrExceptions() =
        synchronized(LOGGER_LOCK) {
            sshTest("exit", password = SERVER_PASSWORD) { env ->
                val wrong =
                    java.util.UUID
                        .randomUUID()
                        .toString()
                val credentials = SshCredentials.Password { wrong.toCharArray() }
                val config = env.config(credentials = credentials)
                val previous = JSch.getLogger()
                val messages = java.util.concurrent.ConcurrentLinkedQueue<String>()
                val logger =
                    object : Logger {
                        override fun isEnabled(level: Int): Boolean = true

                        override fun log(
                            level: Int,
                            message: String,
                        ) {
                            messages.add(message)
                        }

                        override fun log(
                            level: Int,
                            message: String,
                            cause: Throwable,
                        ) {
                            messages.add(message)
                            messages.add(cause.stackTraceToString())
                        }
                    }
                JSch.setLogger(logger)
                try {
                    val failure = runCatching { SshExecTransport.open(config).close() }.exceptionOrNull()
                    assertTrue(failure is SshTransportException.AuthenticationFailed, "expected authentication failure")
                    assertTrue(env.server.authenticationAttempts > 0)
                    assertTrue(messages.isNotEmpty(), "JSch logger did not observe the connection")
                    val exposed = failure.stackTraceToString() + config.toString() + credentials.toString() + messages.joinToString()
                    assertTrue(wrong !in exposed, "password exposed through SSH diagnostics")
                    assertTrue(SERVER_PASSWORD !in exposed, "server password exposed through SSH diagnostics")
                } finally {
                    JSch.setLogger(previous)
                }
            }
        }

    @Test
    fun rejectsAnUnauthorizedKeyWithoutLeakingKeyMaterial() =
        sshTest("exit", authorizeUser = false) { env ->
            val failure =
                assertFailsWithSuspend<SshTransportException.AuthenticationFailed> {
                    SshExecTransport.open(env.config())
                }

            val privateKey = readUtf8(env.user.privateKeyPath)
            val text = flatten(failure) + env.config().toString()
            assertTrue("PRIVATE KEY" !in text)
            assertTrue(privateKey.substringAfter("PRIVATE KEY-----").take(32).trim() !in text)
            assertTrue(env.server.authenticationAttempts > 0)
        }

    @Test
    fun authenticatesWithAnEncryptedKeyFileAndHidesThePassphrase() =
        synchronized(LOGGER_LOCK) {
            runBlocking {
                val root = Files.createTempDirectory("herdr-ssh-encrypted-key-")
                val passphrase = "key-passphrase-canary-5d2"
                try {
                    val keyPair = KeyPair.genKeyPair(JSch(), KeyPair.RSA, 2048)
                    val privateKey = root.resolve("encrypted_id_rsa")
                    Files.newOutputStream(privateKey).use {
                        keyPair.writeOpenSSHv1PrivateKey(it, passphrase.toByteArray())
                    }
                    val publicLine =
                        ByteArrayOutputStream()
                            .also { keyPair.writePublicKey(it, "herdr-test") }
                            .toString(Charsets.UTF_8)
                    val publicKey =
                        PublicKeyEntry
                            .parsePublicKeyEntry(publicLine)
                            .resolvePublicKey(null, emptyMap<String, String>(), PublicKeyEntryResolver.IGNORING)
                    val server =
                        EmbeddedSshServer.start(
                            root.resolve("server"),
                            remoteFixtureCommand("protocol"),
                            authorizedKey = publicKey,
                        )
                    val store = InMemorySshHostKeyStore()
                    store.record("127.0.0.1", server.port, server.hostKey)

                    fun config(secret: String) =
                        SshExecConfig(
                            host = "127.0.0.1",
                            user = "tester",
                            port = server.port,
                            credentials = SshCredentials.KeyFiles(listOf(privateKey)) { secret.toByteArray() },
                            hostKeys = SshHostKeyVerification(store),
                        )
                    val messages = java.util.concurrent.ConcurrentLinkedQueue<String>()
                    val previousLogger = JSch.getLogger()
                    JSch.setLogger(
                        object : Logger {
                            override fun isEnabled(level: Int): Boolean = true

                            override fun log(
                                level: Int,
                                message: String,
                            ) {
                                messages.add(message)
                            }

                            override fun log(
                                level: Int,
                                message: String,
                                cause: Throwable,
                            ) {
                                messages.add(message)
                                messages.add(cause.stackTraceToString())
                            }
                        },
                    )
                    try {
                        val transport = SshExecTransport.open(config(passphrase))
                        try {
                            assertEquals(1, withTimeout(DEADLINE_MILLIS) { transport.read(ByteArray(1)) })
                        } finally {
                            transport.close()
                        }

                        val rejectedPassphrase = "wrong-passphrase-canary-1a7"
                        val rejectedConfig = config(rejectedPassphrase)
                        val failure =
                            assertFailsWithSuspend<SshTransportException.AuthenticationFailed> {
                                SshExecTransport.open(rejectedConfig)
                            }
                        val keyText = Files.readString(privateKey)
                        val keyPayload = keyText.lineSequence().first { !it.startsWith("-----") && it.isNotBlank() }
                        assertTrue(messages.isNotEmpty(), "JSch logger did not observe the connection")
                        val text = failure.stackTraceToString() + rejectedConfig + rejectedConfig.credentials + messages.joinToString()
                        assertTrue(passphrase !in text, "the key passphrase reached diagnostics")
                        assertTrue(rejectedPassphrase !in text, "the rejected passphrase reached diagnostics")
                        assertTrue(keyText !in text && keyPayload !in text, "private key reached diagnostics")
                    } finally {
                        JSch.setLogger(previousLogger)
                        server.close()
                    }
                } finally {
                    root.toFile().deleteRecursively()
                }
            }
        }

    @Test
    fun publicKeyConnectionDoesNotPersistCredentialsInKnownHosts() =
        sshTest("protocol") { env ->
            val sdkDirectory = Files.createDirectory(env.root.resolve("sdk-owned"))
            val knownHosts = sdkDirectory.resolve("known_hosts")
            val store = KnownHostsFile.load(knownHosts)
            val credentials = SshCredentials.KeyFiles(listOf(env.user.privateKeyPath))
            val transport =
                SshExecTransport.open(
                    env.config(
                        credentials = credentials,
                        verification = SshHostKeyVerification(store, UnknownHostKeyPolicy.REGISTER_ON_FIRST_USE),
                    ),
                )
            try {
                assertEquals(1, withTimeout(DEADLINE_MILLIS) { transport.read(ByteArray(1)) })
            } finally {
                transport.close()
            }
            assertTrue(Files.isRegularFile(knownHosts), "known_hosts was not written")
            val key = Files.readString(env.user.privateKeyPath)
            val payload = key.lineSequence().first { !it.startsWith("-----") && it.isNotBlank() }
            Files.walk(sdkDirectory).use { paths ->
                paths.filter { Files.isRegularFile(it) }.forEach { path ->
                    val contents = Files.readString(path)
                    assertTrue(key !in contents && payload !in contents, "private key persisted in SDK-owned files")
                }
            }
        }

    @Test
    fun appliesTheConfiguredReadAndWriteByteCaps() =
        sshTest("fragmented") { env ->
            val transport = SshExecTransport.open(env.config(maxReadBytes = 1, maxWriteBytes = 2))
            try {
                val first = ByteArray(2)
                assertEquals(1, withTimeout(DEADLINE_MILLIS) { transport.read(first, 0, 2) })
                assertEquals('A'.code.toByte(), first[0])

                assertEquals(2, withTimeout(DEADLINE_MILLIS) { transport.write(byteArrayOf(1, 2, 3, 4), 0, 4) })
                withTimeout(DEADLINE_MILLIS) { transport.writeFully(byteArrayOf(5)) }

                val second = ByteArray(1)
                env.readExactly(transport, second)
                assertEquals('B'.code.toByte(), second[0])
            } finally {
                transport.close()
            }
        }

    @Test
    fun reportsEofTheRemoteExitStatusAndClosedWrites() =
        sshTest("exit") { env ->
            val transport = SshExecTransport.open(env.config())
            try {
                assertEquals(-1, withTimeout(DEADLINE_MILLIS) { transport.read(ByteArray(1), 0, 1) })
                assertEquals(23, withTimeout(DEADLINE_MILLIS) { transport.awaitExit() })
                assertFailsWithSuspend<SshTransportException.SessionClosed> {
                    transport.write(byteArrayOf(1), 0, 1)
                }
            } finally {
                transport.close()
                transport.close()
            }
            env.server.awaitNoActiveSessions(DEADLINE_MILLIS)
            awaitNoConnectThread(env.host)
        }

    @Test
    fun cancellingABlockedReadClosesTheSession() =
        sshTest("block") { env ->
            val transport = SshExecTransport.open(env.config())
            val ready = ByteArray(1)
            assertEquals(1, withTimeout(DEADLINE_MILLIS) { transport.read(ready) })

            val reader = async(start = CoroutineStart.UNDISPATCHED) { transport.read(ByteArray(1)) }
            reader.cancelAndJoin()

            env.server.awaitNoActiveSessions(DEADLINE_MILLIS)
            assertFailsWithSuspend<SshTransportException.SessionClosed> { transport.read(ByteArray(1)) }
            transport.close()
        }

    @Test
    fun closeReleasesBlockedReadsAndIsIdempotent() =
        sshTest("block") { env ->
            val transport = SshExecTransport.open(env.config())
            val ready = ByteArray(1)
            assertEquals(1, withTimeout(DEADLINE_MILLIS) { transport.read(ready) })
            val readers =
                List(3) {
                    async(start = CoroutineStart.UNDISPATCHED) {
                        runCatching { transport.read(ByteArray(1)) }
                    }
                }

            transport.close()
            transport.close()

            assertTrue(
                withTimeout(DEADLINE_MILLIS) { readers.map { it.await() } }
                    .all { it.getOrNull() == -1 || it.exceptionOrNull() is SshTransportException.SessionClosed },
            )
            env.server.awaitNoActiveSessions(DEADLINE_MILLIS)
        }

    @Test
    fun cancellingTheExitWaitClosesTheTransport() =
        sshTest("stuck-write") { env ->
            val transport = SshExecTransport.open(env.config())
            val waiter = async(start = CoroutineStart.UNDISPATCHED) { transport.awaitExit() }
            waiter.cancelAndJoin()

            env.server.awaitNoActiveSessions(DEADLINE_MILLIS)
            assertFailsWithSuspend<SshTransportException.SessionClosed> { transport.read(ByteArray(1)) }
            transport.close()
        }

    @Test
    fun cancellingABlockedWriteClosesTheTransport() =
        sshTest("stuck-write") { env ->
            val transport = SshExecTransport.open(env.config(maxWriteBytes = 1024 * 1024))
            val writer =
                async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching {
                        repeat(WRITE_CHUNKS) { transport.writeFully(ByteArray(1024 * 1024)) }
                    }
                }
            try {
                val blocked = runCatching { withTimeout(1_000) { writer.await() } }.isFailure
                assertTrue(blocked, "the write should block while the remote reads nothing")
                writer.cancelAndJoin()
                env.server.awaitNoActiveSessions(DEADLINE_MILLIS)
                assertFailsWithSuspend<SshTransportException.SessionClosed> { transport.read(ByteArray(1)) }
            } finally {
                transport.close()
                writer.cancelAndJoin()
            }
        }

    @Test
    fun enforcesThePendingOperationLimitBeforeQueueing() =
        sshTest("block") { env ->
            val transport = SshExecTransport.open(env.config(maxPendingReads = 1))
            try {
                val ready = ByteArray(1)
                assertEquals(1, withTimeout(DEADLINE_MILLIS) { transport.read(ready) })
                val blocked =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        runCatching { transport.read(ByteArray(1)) }
                    }
                assertFailsWithSuspend<SshTransportException.LimitExceeded> {
                    transport.read(ByteArray(1))
                }
                transport.close()
                blocked.await()
            } finally {
                transport.close()
            }
        }

    @Test
    fun boundsTheStandardErrorTail() =
        sshTest("stderr") { env ->
            val transport = SshExecTransport.open(env.config(stderrTailBytes = 64))
            try {
                assertEquals(-1, withTimeout(DEADLINE_MILLIS) { transport.read(ByteArray(1)) })
                assertEquals(0, withTimeout(DEADLINE_MILLIS) { transport.awaitExit() })
                assertEquals(64, transport.stderrTail().size)
                assertTrue(transport.stderrTail().all { it == 'e'.code.toByte() })
            } finally {
                transport.close()
            }
        }

    @Test
    fun waitsForTheExitStatusForTheConfiguredTime() =
        sshTest("stuck-write") { env ->
            val transport = SshExecTransport.open(env.config(remoteExitTimeoutMillis = 200))
            try {
                assertFailsWithSuspend<SshTransportException.RemoteExitTimeout> { transport.awaitExit() }
            } finally {
                transport.close()
            }
            env.server.awaitNoActiveSessions(DEADLINE_MILLIS)
        }

    @Test
    fun runsAHeadlessExecWithoutAPtyAndQuotesTheCommand() =
        sshTest("protocol") { env ->
            val command = listOf("hc", "connect", "--session", "test box")
            val transport = SshExecTransport.open(env.config(command = command))
            try {
                assertEquals(1, withTimeout(DEADLINE_MILLIS) { transport.read(ByteArray(1)) })
                assertEquals("'hc' 'connect' '--session' 'test box'", env.server.commands.single())
                assertEquals(false, env.server.ptyRequested)
            } finally {
                transport.close()
            }
        }

    @Test
    fun validatesConfigurationAndZeroLengthOperationsAtTheBoundary() =
        sshTest("block") { env ->
            assertFailsWith<IllegalArgumentException> { env.config(host = " ") }
            assertFailsWith<IllegalArgumentException> { env.config(userName = "two words") }
            assertFailsWith<IllegalArgumentException> { env.config(port = 0) }
            assertFailsWith<IllegalArgumentException> { env.config(port = 65536) }
            assertFailsWith<IllegalArgumentException> { env.config(command = emptyList()) }
            assertFailsWith<IllegalArgumentException> { env.config(command = listOf("hc", "a\u0000b")) }
            assertFailsWith<IllegalArgumentException> { env.config(connectTimeoutMillis = 0) }
            assertFailsWith<IllegalArgumentException> { env.config(stderrTailBytes = -1) }
            assertFailsWith<IllegalArgumentException> { env.config(maxPendingReads = 0) }
            assertFailsWith<IllegalArgumentException> { env.config(maxWriteBytes = 16 * 1024 * 1024 + 1) }

            val command = mutableListOf("hc", "connect")
            val config = env.config(command = command)
            command[0] = "mutated"
            assertEquals(listOf("hc", "connect"), config.remoteCommand)

            val transport = SshExecTransport.open(env.config())
            try {
                assertEquals(0, transport.read(ByteArray(1), 0, 0))
                assertEquals(0, transport.write(ByteArray(1), 0, 0))
                assertFailsWith<IndexOutOfBoundsException> { transport.read(ByteArray(1), -1, 1) }
            } finally {
                transport.close()
            }
        }

    @Test
    fun authenticatesWithTheCorrectPassword() =
        sshTest("protocol", password = SERVER_PASSWORD) { env ->
            val transport =
                SshExecTransport.open(
                    env.config(credentials = SshCredentials.Password { SERVER_PASSWORD.toCharArray() }),
                )
            try {
                val startup = ByteArray(3)
                env.readExactly(transport, startup)
                assertContentEquals(byteArrayOf(0, 0xff.toByte(), 10), startup)
            } finally {
                transport.close()
            }
        }

    @Test
    fun deliversBytesTheRemoteWritesBeforeTheClientWrites() =
        runBlocking {
            val root = Files.createTempDirectory("herdr-ssh-immediate-")
            val env = SshTestEnv(root)
            val payload = ByteArray(64 * 1024) { (it % 251).toByte() }
            val server =
                EmbeddedSshServer.start(
                    root.resolve("server"),
                    authorizedKey = env.user.publicKey,
                    immediateOutput = payload,
                )
            env.attach(server)
            try {
                repeat(5) {
                    val transport = SshExecTransport.open(env.config())
                    try {
                        val received = ByteArray(payload.size)
                        env.readExactly(transport, received)
                        assertContentEquals(payload, received)
                    } finally {
                        transport.close()
                    }
                }
            } finally {
                server.close()
                root.toFile().deleteRecursively()
            }
        }

    @Test
    fun cancellingOpenDoesNotLeakALiveSession() =
        runBlocking {
            val root = Files.createTempDirectory("herdr-ssh-cancel-open-")
            val env = SshTestEnv(root)
            val server =
                EmbeddedSshServer.start(
                    root.resolve("server"),
                    remoteFixtureCommand("protocol"),
                    authorizedKey = env.user.publicKey,
                )
            env.attach(server)
            try {
                DelayingForwarder(targetPort = server.port, delayMillis = 500).use { forwarder ->
                    val store = InMemorySshHostKeyStore()
                    store.record(env.host, forwarder.port, server.hostKey)
                    val config = env.config(port = forwarder.port, verification = SshHostKeyVerification(store))
                    val working = SshExecTransport.open(config)
                    try {
                        assertEquals(1, withTimeout(DEADLINE_MILLIS) { working.read(ByteArray(1)) })
                    } finally {
                        working.close()
                    }
                    awaitNoConnectThread(env.host)

                    val failure =
                        runCatching { withTimeout(100) { SshExecTransport.open(config) } }.exceptionOrNull()
                    assertTrue(failure is TimeoutCancellationException, "expected a timeout, got $failure")
                    awaitNoConnectThread(env.host)
                }
            } finally {
                server.close()
                root.toFile().deleteRecursively()
            }
        }

    @Test
    fun usesAKnownHostsFileAsTheHostKeyStore() =
        sshTest("protocol") { env ->
            val file = KnownHostsFile.load(env.root.resolve("known_hosts"))
            file.record(env.host, env.port, env.server.hostKey)
            val transport = SshExecTransport.open(env.config(verification = SshHostKeyVerification(file)))
            try {
                assertEquals(1, withTimeout(DEADLINE_MILLIS) { transport.read(ByteArray(1)) })
            } finally {
                transport.close()
            }

            file.record(env.host, env.port, sshHostKeyOf(env.other.publicKey))
            val failure =
                assertFailsWithSuspend<SshTransportException.HostKeyRejected> {
                    SshExecTransport.open(env.config(verification = SshHostKeyVerification(file)))
                }
            assertEquals(SshTransportException.HostKeyRejected.Reason.CHANGED, failure.reason)
        }

    private suspend fun awaitNoConnectThread(host: String) {
        val deadline = System.nanoTime() + DEADLINE_MILLIS * 1_000_000
        while (true) {
            val leaked = Thread.getAllStackTraces().keys.filter { it.name.startsWith("Connect thread $host") }
            if (leaked.isEmpty()) return
            val names = leaked.map { it.name }
            assertTrue(System.nanoTime() < deadline, "an SSH session thread outlived its transport: $names")
            delay(POLL_MILLIS)
        }
    }

    private suspend fun awaitDiagnostics(
        transport: SshExecTransport,
        marker: String,
    ) {
        withTimeout(DEADLINE_MILLIS) {
            while (marker !in transport.stderrTail().decodeToString()) delay(POLL_MILLIS)
        }
    }

    private suspend fun assertCredentialLoadFailure(
        env: SshTestEnv,
        credentials: SshCredentials,
    ) {
        val failure =
            runCatching {
                withTimeout(DEADLINE_MILLIS) { SshExecTransport.open(env.config(credentials = credentials)).close() }
            }.exceptionOrNull()
        assertEquals(0, env.server.authenticationAttempts)
        assertTrue(
            failure is SshTransportException.AuthenticationFailed,
            "Expected AuthenticationFailed, got ${failure?.javaClass?.simpleName}",
        )
        assertTrue(CREDENTIAL_LOAD_MARKER !in failure.stackTraceToString(), "credential loading details reached SSH diagnostics")
    }

    private fun failCredentialSupplier(): Nothing =
        throw IllegalStateException(CREDENTIAL_LOAD_MARKER, IOException(CREDENTIAL_LOAD_MARKER)).apply {
            addSuppressed(IOException(CREDENTIAL_LOAD_MARKER))
        }

    private fun flatten(failure: Throwable): String {
        val text = StringBuilder()
        var current: Throwable? = failure
        while (current != null) {
            text
                .append(current.toString())
                .append('|')
                .append(current.message)
                .append('|')
            current = current.cause
        }
        return text.toString()
    }

    private suspend inline fun <reified T : Throwable> assertFailsWithSuspend(block: suspend () -> Unit): T {
        try {
            block()
        } catch (failure: Throwable) {
            assertTrue(failure is T, "Expected ${T::class.simpleName}, got $failure")
            return failure
        }
        fail("Expected ${T::class.simpleName}")
    }

    private fun sshTest(
        mode: String,
        password: String? = null,
        authorizeUser: Boolean = true,
        block: suspend kotlinx.coroutines.CoroutineScope.(SshTestEnv) -> Unit,
    ) = runBlocking {
        val root = Files.createTempDirectory("herdr-ssh-transport-")
        val env = SshTestEnv(root)
        val server =
            EmbeddedSshServer.start(
                root.resolve("server"),
                remoteFixtureCommand(mode),
                authorizedKey =
                    when {
                        password != null -> null
                        authorizeUser -> env.user.publicKey
                        else -> env.other.publicKey
                    },
                password = password,
            )
        env.attach(server)
        try {
            block(env)
        } finally {
            server.close()
            root.toFile().deleteRecursively()
        }
    }

    private fun remoteFixtureCommand(mode: String): List<String> =
        listOf(
            File(System.getProperty("java.home"), "bin/java").absolutePath,
            "-cp",
            System.getProperty("java.class.path"),
            Fixture::class.java.name,
            mode,
        )

    private companion object {
        private val LOGGER_LOCK = Any()
        private const val DEADLINE_MILLIS = 15_000L
        private const val POLL_MILLIS = 10L
        private const val SERVER_PASSWORD = "correct-horse-battery-42"
        private const val CREDENTIAL_LOAD_MARKER = "synthetic-credential-load-canary-a9405806"
        private const val WRITE_CHUNKS = 64
    }
}

internal class SshTestEnv(
    val root: Path,
) {
    val host: String = "127.0.0.1"
    val user: TestSshKey = TestSshKey(keyDirectory("user"))
    val other: TestSshKey = TestSshKey(keyDirectory("other"))

    lateinit var server: EmbeddedSshServer

    fun attach(value: EmbeddedSshServer) {
        server = value
    }

    val port: Int get() = server.port

    fun config(
        verification: SshHostKeyVerification = SshHostKeyVerification(knownStore()),
        credentials: SshCredentials = SshCredentials.KeyFiles(listOf(this.user.privateKeyPath)),
        command: List<String> = listOf("hc", "connect"),
        host: String = this.host,
        userName: String = "tester",
        port: Int = this.port,
        connectTimeoutMillis: Int = SshExecConfig.DEFAULT_CONNECT_TIMEOUT_MILLIS,
        remoteExitTimeoutMillis: Long = SshExecConfig.DEFAULT_REMOTE_EXIT_TIMEOUT_MILLIS,
        stderrTailBytes: Int = 4096,
        maxPendingReads: Int = 16,
        maxPendingWrites: Int = 16,
        maxReadBytes: Int = 1024 * 1024,
        maxWriteBytes: Int = 1024 * 1024,
    ): SshExecConfig =
        SshExecConfig(
            host = host,
            user = userName,
            credentials = credentials,
            hostKeys = verification,
            remoteCommand = command,
            port = port,
            connectTimeoutMillis = connectTimeoutMillis,
            remoteExitTimeoutMillis = remoteExitTimeoutMillis,
            stderrTailBytes = stderrTailBytes,
            maxPendingReads = maxPendingReads,
            maxPendingWrites = maxPendingWrites,
            maxReadBytes = maxReadBytes,
            maxWriteBytes = maxWriteBytes,
        )

    fun knownStore(): InMemorySshHostKeyStore = InMemorySshHostKeyStore().apply { record(host, port, server.hostKey) }

    private fun keyDirectory(name: String): Path {
        val directory = root.resolve(name)
        Files.createDirectories(directory)
        return directory
    }

    suspend fun readExactly(
        transport: ByteStreamTransport,
        destination: ByteArray,
    ) {
        var offset = 0
        while (offset < destination.size) {
            val count = withTimeout(15_000) { transport.read(destination, offset, destination.size - offset) }
            assertTrue(count > 0, "unexpected EOF after $offset bytes")
            offset += count
        }
    }
}

/** Accepts an SSH connection and forwards it to [targetPort] after [delayMillis], both directions. */
private class DelayingForwarder(
    private val targetPort: Int,
    private val delayMillis: Long,
) : AutoCloseable {
    private val listener = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    private val sockets = mutableListOf<Socket>()
    private val acceptor =
        Thread(
            {
                while (true) {
                    val client = runCatching { listener.accept() }.getOrNull() ?: break
                    synchronized(sockets) { sockets += client }
                    Thread({ forwardOne(client) }, "forwarder-connection").apply { isDaemon = true }.start()
                }
            },
            "forwarder-accept",
        ).apply {
            isDaemon = true
            start()
        }

    val port: Int get() = listener.localPort

    private fun forwardOne(client: Socket) {
        runCatching {
            Thread.sleep(delayMillis)
            val target = Socket(InetAddress.getLoopbackAddress(), targetPort)
            synchronized(sockets) { sockets += target }
            Thread(
                {
                    runCatching { forward(target.getInputStream(), client.getOutputStream()) }
                },
                "forwarder-down",
            ).apply { isDaemon = true }.start()
            forward(client.getInputStream(), target.getOutputStream())
        }
    }

    override fun close() {
        runCatching { listener.close() }
        synchronized(sockets) {
            sockets.forEach { runCatching { it.close() } }
            sockets.clear()
        }
    }

    private fun forward(
        source: InputStream,
        target: OutputStream,
    ) {
        val buffer = ByteArray(4096)
        while (true) {
            val count = source.read(buffer)
            if (count < 0) break
            target.write(buffer, 0, count)
            target.flush()
        }
    }
}
