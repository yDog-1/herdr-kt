package jp.ydog.herdr.kt.transport.ssh

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.RpcDiscoverRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.SessionException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * End-to-end checks of the SSH transport and session against a dedicated real OpenSSH server and the pinned Core.
 *
 * Each test starts its own sshd and isolated Core session, authenticates with a generated key, runs `hc connect`
 * through the remote login shell, and stops every process before it returns. The class skips when no pinned Core
 * executable or `sshd` is available; see [SSH_E2E_CORE_VARIABLE].
 */
class SshExecCoreInteropTest {
    @Test
    fun helloAndDiscoverRunThroughTheDedicatedSshServer() {
        withSshd { server ->
            runBlocking {
                val transport = open(server, trustedStore(server))
                try {
                    val session = connect(transport)
                    try {
                        val status = withTimeout(DEADLINE_MILLIS) { ServerStatusRpc.status(session) }
                        assertEquals(PINNED_CORE_VERSION, status.version)
                        val document = withTimeout(DEADLINE_MILLIS) { RpcDiscoverRpc.discover(session) }
                        val methods =
                            document
                                .jsonObject
                                .getValue("methods")
                                .jsonArray
                                .map {
                                    it.jsonObject
                                        .getValue("name")
                                        .jsonPrimitive.content
                                }
                        assertEquals(PINNED_SCHEMA_METHOD_COUNT, methods.size)
                        assertTrue("terminal.attach" in methods)
                        assertTrue("rpc.discover" in methods)
                        val diagnostics = transport.stderrTail().decodeToString()
                        assertTrue(
                            "herdr-ssh-e2e diagnostic" in diagnostics,
                            "remote standard error must reach the diagnostic tail: $diagnostics",
                        )
                    } finally {
                        session.close()
                    }
                } finally {
                    transport.close()
                }
            }
        }
    }

    @Test
    fun framedHelloSwitchesModeThroughTheDedicatedSshServer() {
        withSshd { server ->
            runBlocking {
                val transport = open(server, trustedStore(server))
                try {
                    val session = withTimeout(DEADLINE_MILLIS) { HerdrSession.connect(transport, framed = true) }
                    try {
                        val status = withTimeout(DEADLINE_MILLIS) { ServerStatusRpc.status(session) }
                        assertEquals(PINNED_CORE_VERSION, status.version)
                        withTimeout(DEADLINE_MILLIS) { RpcDiscoverRpc.discover(session) }
                    } finally {
                        session.close()
                    }
                } finally {
                    transport.close()
                }
            }
        }
    }

    @Test
    fun rejectsAnUnknownHostKeyWithoutTrustingIt() {
        withSshd { server ->
            val store = InMemorySshHostKeyStore()
            val failure =
                assertFailsWith<SshTransportException.HostKeyRejected> {
                    runBlocking { SshExecTransport.open(server.config(SshHostKeyVerification(store))) }
                }
            assertEquals(SshTransportException.HostKeyRejected.Reason.UNKNOWN, failure.reason)
            assertEquals(server.hostKeyFingerprint, failure.fingerprint)
            assertTrue(store.keys(server.host, server.port).isEmpty(), "a rejected key must not be recorded")
            server.assertNoSessionStarted()
            fetchCoreAbsent(server)
        }
    }

    @Test
    fun firstUseRegistersTheKeyAndLaterConnectionsTrustTheFile() {
        withSshd { server ->
            val file = KnownHostsFile.load(server.knownHostsPath)
            assertEquals(
                PINNED_CORE_VERSION,
                statusVersion(server, SshHostKeyVerification(file, UnknownHostKeyPolicy.REGISTER_ON_FIRST_USE)),
            )
            val recorded = file.keys(server.host, server.port)
            assertEquals(listOf(server.hostKeyFingerprint), recorded.map { it.fingerprint })
            val contents = Files.readString(server.knownHostsPath)
            assertTrue(
                contents.contains("[${server.host}]:${server.port}"),
                "known_hosts must record the non-default port: $contents",
            )

            val reloaded = KnownHostsFile.load(server.knownHostsPath)
            assertEquals(PINNED_CORE_VERSION, statusVersion(server, SshHostKeyVerification(reloaded)))
        }
    }

    @Test
    fun rejectsAChangedHostKeyAfterFirstUseUnderEveryPolicy() {
        val setup = SshE2eSetup.require()
        val storeRoot = Files.createTempDirectory(Paths.get("/tmp"), "hsk-")
        try {
            val storePath = storeRoot.resolve("known_hosts")
            val first = DedicatedSshd.start(setup)
            val port = first.port
            val firstFingerprint = first.hostKeyFingerprint
            first.use { server ->
                val file = KnownHostsFile.load(storePath)
                assertEquals(
                    PINNED_CORE_VERSION,
                    statusVersion(server, SshHostKeyVerification(file, UnknownHostKeyPolicy.REGISTER_ON_FIRST_USE)),
                )
                assertEquals(firstFingerprint, file.keys(server.host, port).single().fingerprint)
                server.stopCoreServerIfRunning()
                server.awaitNoSessions()
            }
            val trustedBefore = Files.readAllBytes(storePath)

            DedicatedSshd.start(setup, port).use { second ->
                assertNotEquals(firstFingerprint, second.hostKeyFingerprint, "the second server must present a new key")
                val file = KnownHostsFile.load(storePath)
                val failure =
                    assertFailsWith<SshTransportException.HostKeyRejected> {
                        runBlocking {
                            SshExecTransport.open(
                                second.config(SshHostKeyVerification(file, UnknownHostKeyPolicy.REGISTER_ON_FIRST_USE)),
                            )
                        }
                    }
                assertEquals(SshTransportException.HostKeyRejected.Reason.CHANGED, failure.reason)
                assertEquals(second.hostKeyFingerprint, failure.fingerprint)
                assertEquals(firstFingerprint, file.keys(second.host, port).single().fingerprint)
                assertContentEquals(
                    trustedBefore,
                    Files.readAllBytes(storePath),
                    "a rejected changed key must not rewrite known_hosts",
                )
                second.awaitNoSessions()
            }
        } finally {
            storeRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun rejectsKeyAuthenticationFailureWithoutDisclosingTheCredential() {
        withSshd { server ->
            val credentials = SshCredentials.KeyFiles(listOf(server.unauthorizedClientKey))
            val failure =
                assertFailsWith<SshTransportException.AuthenticationFailed> {
                    runBlocking {
                        SshExecTransport.open(server.config(trustedStore(server), credentials = credentials))
                    }
                }
            assertEquals("SSH authentication failed", failure.message)
            val privateKey = Files.readString(server.unauthorizedClientKey)
            val body = privateKey.lineSequence().first { it.isNotBlank() && !it.startsWith("-----") }
            val rendered = failure.stackTraceToString()
            assertFalse(rendered.contains(body), "the exception must not contain private key material")
            assertFalse(
                rendered.contains(server.unauthorizedClientKey.toString()),
                "the exception must not name the key file",
            )
            server.assertNoSessionStarted()
            fetchCoreAbsent(server)
        }
    }

    @Test
    fun cancellingABlockedReadClosesTheTransportWithoutLeakingSessions() {
        withSshd { server ->
            runBlocking {
                val transport = open(server, trustedStore(server))
                try {
                    assertFailsWith<TimeoutCancellationException> {
                        withTimeout(CANCEL_MILLIS) { transport.read(ByteArray(1)) }
                    }
                    assertFailsWith<SshTransportException.SessionClosed> {
                        withTimeout(CANCEL_MILLIS) { transport.read(ByteArray(1)) }
                    }
                } finally {
                    transport.close()
                }
            }
        }
    }

    @Test
    fun cancellingAPendingRpcReturnsPromptlyWithoutClosingTheSession() {
        withSshd { server ->
            runBlocking {
                val transport = open(server, trustedStore(server))
                try {
                    val session = connect(transport)
                    try {
                        val run =
                            withTimeout(DEADLINE_MILLIS) {
                                TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", "sleep 600")))
                            }
                        val startedAt = System.nanoTime()
                        assertFailsWith<TimeoutCancellationException> {
                            // The server-side wait is far longer than the client cancel, so only a real cancel
                            // returns promptly; an ignored cancel would take the server side wait.
                            withTimeout(CANCEL_MILLIS) {
                                TerminalWaitRpc.wait(
                                    session,
                                    terminal = OptionalNullable.Value(run.address),
                                    timeout = OptionalNullable.Value(SERVER_WAIT_SECONDS),
                                )
                            }
                        }
                        val elapsedMillis = (System.nanoTime() - startedAt) / NANOS_PER_MILLI
                        assertTrue(
                            elapsedMillis < PROMPT_CANCEL_MILLIS,
                            "cancellation must return before the server-side wait: $elapsedMillis ms",
                        )
                        assertFalse(session.isClosed, "cancelling one call must not close the session")
                    } finally {
                        session.close()
                    }
                } finally {
                    transport.close()
                }
            }
        }
    }

    @Test
    fun releasesAPendingRpcWhenTheServerDisconnects() {
        withSshd { server ->
            runBlocking {
                val transport = open(server, trustedStore(server))
                try {
                    val session = connect(transport)
                    try {
                        val status = withTimeout(DEADLINE_MILLIS) { ServerStatusRpc.status(session) }
                        assertEquals(PINNED_CORE_VERSION, status.version)
                        val run =
                            withTimeout(DEADLINE_MILLIS) {
                                TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", "sleep 600")))
                            }
                        val pending =
                            async {
                                runCatching {
                                    TerminalWaitRpc.wait(
                                        session,
                                        terminal = OptionalNullable.Value(run.address),
                                        timeout = OptionalNullable.Value(SERVER_WAIT_SECONDS),
                                    )
                                }
                            }
                        // Let the wait leave the client and reach Core, so the disconnect has a request in flight.
                        delay(PENDING_SETTLE_MILLIS)
                        server.disconnectSessions()
                        val outcome = withTimeout(DISCONNECT_MILLIS) { pending.await() }
                        val failure = outcome.exceptionOrNull()
                        assertTrue(
                            failure is SessionException,
                            "a pending RPC must fail when the connection drops, not complete: $outcome",
                        )
                        assertTrue(session.isClosed, "a disconnected session must report that it ended")
                    } finally {
                        session.close()
                    }
                } finally {
                    transport.close()
                }
            }
        }
    }

    /** Fails the test when the isolated Core server was started by a connection that should have been rejected. */
    private fun fetchCoreAbsent(server: DedicatedSshd) {
        assertFalse(server.stopCoreServerIfRunning(), "Core must not start for a rejected connection")
    }

    private fun withSshd(block: (DedicatedSshd) -> Unit) {
        DedicatedSshd.start(SshE2eSetup.require()).use { server ->
            block(server)
            // A bridge can still wait for a Core reply after the client closes; stopping Core ends it.
            server.stopCoreServerIfRunning()
            server.awaitNoSessions()
        }
    }

    private suspend fun open(
        server: DedicatedSshd,
        verification: SshHostKeyVerification,
    ): SshExecTransport = withTimeout(DEADLINE_MILLIS) { SshExecTransport.open(server.config(verification)) }

    private suspend fun connect(transport: SshExecTransport): HerdrSession =
        withTimeout(DEADLINE_MILLIS) { HerdrSession.connect(transport) }

    private fun statusVersion(
        server: DedicatedSshd,
        verification: SshHostKeyVerification,
    ): String =
        runBlocking {
            val transport = open(server, verification)
            try {
                val session = connect(transport)
                try {
                    withTimeout(DEADLINE_MILLIS) { ServerStatusRpc.status(session).version }
                } finally {
                    session.close()
                }
            } finally {
                transport.close()
            }
        }

    private fun trustedStore(server: DedicatedSshd): SshHostKeyVerification =
        SshHostKeyVerification(
            InMemorySshHostKeyStore().also { it.record(server.host, server.port, server.hostKey) },
        )

    private companion object {
        const val NANOS_PER_MILLI: Long = 1_000_000
        const val DEADLINE_MILLIS: Long = 30_000
        const val CANCEL_MILLIS: Long = 1_500
        const val PROMPT_CANCEL_MILLIS: Long = 10_000
        const val DISCONNECT_MILLIS: Long = 10_000
        const val PENDING_SETTLE_MILLIS: Long = 500
        const val SERVER_WAIT_SECONDS: Double = 250.0
    }
}
