package jp.ydog.herdr.kt.transport.ssh

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.Identity
import com.jcraft.jsch.IdentityRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchChangedHostKeyException
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.JSchUnknownHostKeyException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import jp.ydog.herdr.kt.transport.BlockingIoFailure
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.DiagnosticTail
import jp.ydog.herdr.kt.transport.OperationGate
import jp.ydog.herdr.kt.transport.awaitBlockingIo
import jp.ydog.herdr.kt.transport.checkByteRange
import jp.ydog.herdr.kt.transport.newTransportExecutor
import jp.ydog.herdr.kt.transport.ssh.resolved.SshCredentialProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.Vector

/**
 * A [ByteStreamTransport] that runs a remote command through an SSH exec channel without a PTY.
 *
 * Reads take bytes from the remote command's standard output and writes send bytes to its standard input, so the
 * protocol is carried unchanged. Standard error never appears in [read]; it only fills the bounded
 * [stderrTail] diagnostic buffer.
 *
 * One transport owns one SSH session and one exec channel. Each read and write checks the configured limits before
 * it starts or allocates. [close] releases the channel, the session, and the worker threads, and is safe to call
 * more than once. Cancelling [read], [write], or [awaitExit] closes the transport.
 */
public class SshExecTransport private constructor(
    private val config: SshExecConfig,
    private val session: Session,
    private val channel: ChannelExec,
    private val input: InputStream,
    private val output: OutputStream,
    private val stderrTail: DiagnosticTail,
    private val stderrStream: InputStream,
    private val stderrThread: Thread,
) : ByteStreamTransport {
    private val lifecycleLock = Any()
    private val readCopyLock = Any()
    private val readExecutor = newTransportExecutor("ssh-read")
    private val writeExecutor = newTransportExecutor("ssh-write")
    private val readGate = OperationGate(config.maxPendingReads)
    private val writeGate = OperationGate(config.maxPendingWrites)

    @Volatile private var closed = false

    /** Returns a copy of the most recent standard error bytes, up to `stderrTailBytes`. */
    public fun stderrTail(): ByteArray = stderrTail.snapshot()

    /**
     * Waits until the remote command finishes and returns its exit status, or `-1` when the server reported none.
     *
     * Throws [SshTransportException.RemoteExitTimeout] when the command does not finish within
     * `remoteExitTimeoutMillis`. Cancelling the wait closes the transport.
     */
    public suspend fun awaitExit(): Int {
        try {
            val deadline = System.nanoTime() + config.remoteExitTimeoutMillis * NANOS_PER_MILLI
            while (!channel.isClosed) {
                if (System.nanoTime() >= deadline) {
                    throw SshTransportException.RemoteExitTimeout(config.remoteExitTimeoutMillis)
                }
                delay(EXIT_POLL_MILLIS)
            }
            return channel.exitStatus
        } catch (cancellation: CancellationException) {
            closeQuietly()
            throw cancellation
        }
    }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        checkByteRange(destination.size, offset, length)
        if (length == 0) return 0
        if (!readGate.tryAcquire()) throw SshTransportException.LimitExceeded("Too many pending read operations")
        try {
            checkOpen()
            val (count, bytes) =
                awaitBlockingIo(
                    readExecutor,
                    onFailure = ::streamFailure,
                    onCancellation = ::closeQuietly,
                    cancellationBarrier = readCopyLock,
                ) {
                    val buffer = ByteArray(minOf(length, config.maxReadBytes))
                    input.read(buffer) to buffer
                }
            if (count > 0) {
                val context = currentCoroutineContext()
                synchronized(readCopyLock) {
                    context.ensureActive()
                    bytes.copyInto(destination, offset, 0, count)
                }
            }
            return count
        } finally {
            readGate.release()
        }
    }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        checkByteRange(source.size, offset, length)
        if (length == 0) return 0
        if (!writeGate.tryAcquire()) throw SshTransportException.LimitExceeded("Too many pending write operations")
        try {
            checkWritable()
            val accepted = minOf(length, config.maxWriteBytes)
            val copy = source.copyOfRange(offset, offset + accepted)
            return awaitBlockingIo(
                writeExecutor,
                onFailure = ::streamFailure,
                onCancellation = ::closeQuietly,
            ) {
                output.write(copy)
                output.flush()
                accepted
            }
        } finally {
            writeGate.release()
        }
    }

    override fun close() {
        synchronized(lifecycleLock) {
            closed = true
            runCatching { channel.disconnect() }
            runCatching { session.disconnect() }
            runCatching { input.close() }
            runCatching { output.close() }
            runCatching { stderrStream.close() }
            runCatching { stderrThread.interrupt() }
            readExecutor.shutdown()
            writeExecutor.shutdown()
        }
    }

    private fun checkOpen() {
        if (closed) throw SshTransportException.SessionClosed("SSH transport is closed")
    }

    private fun checkWritable() {
        if (closed || channel.isClosed) throw SshTransportException.SessionClosed("SSH session is closed")
    }

    private fun streamFailure(kind: BlockingIoFailure): SshTransportException =
        SshTransportException.SessionClosed(
            when (kind) {
                BlockingIoFailure.IO, BlockingIoFailure.FAILED -> "SSH stream I/O failed"
                BlockingIoFailure.INTERRUPTED -> "SSH stream operation interrupted"
                BlockingIoFailure.UNAVAILABLE -> "SSH transport is closed"
            },
        )

    private fun closeQuietly() {
        runCatching { close() }
    }

    public companion object {
        /**
         * Connects to the configured server, verifies its host key, authenticates, and starts the remote command.
         *
         * Throws [SshTransportException.HostKeyRejected] before authentication when host key verification fails,
         * [SshTransportException.AuthenticationFailed] when a credential cannot be loaded or none is accepted, and
         * [SshTransportException.ConnectionFailed] for any other connection failure.
         * Credential loading exceptions omit their details. Supplier cancellation and JVM errors propagate unchanged.
         */
        public suspend fun open(config: SshExecConfig): SshExecTransport =
            awaitLegacySshOpen { attempt -> start(config, resolved = false, null, attempt) }

        internal suspend fun openResolved(
            config: SshExecConfig,
            route: ResolvedSshRoute,
            credentialProvider: SshCredentialProvider?,
            opens: ResolvedSshOpens = resolvedSshOpens,
            newJsch: () -> JSch = ::JSch,
        ): SshExecTransport = opens.open(route) { start(config, resolved = true, credentialProvider, it, newJsch) }

        private fun start(
            config: SshExecConfig,
            resolved: Boolean,
            credentialProvider: SshCredentialProvider?,
            attempt: SshOpenAttempt,
            newJsch: () -> JSch = ::JSch,
        ): SshExecTransport {
            attempt.checkOpening()
            val endpoint = if (resolved) config.host to config.port else null
            val repository = JschHostKeyRepository(config.hostKeys, endpoint)
            val jsch = newJsch().apply { hostKeyRepository = repository }
            val session =
                jsch.getSession(config.user, config.host, config.port).apply {
                    setConfig("StrictHostKeyChecking", "yes")
                    setConfig("PreferredAuthentications", "publickey,password")
                    userInfo = HeadlessUserInfo
                    attempt.socketFactory(config.connectTimeoutMillis)?.let(::setSocketFactory)
                }
            attempt.registerSession(session)
            try {
                loadCredentials(jsch, session, config.credentials, credentialProvider, resolved, attempt)
                connect(config, repository, session, resolved, attempt)
            } finally {
                if (resolved) credentialCallback(resolved) { jsch.identityRepository.removeAll() }
            }
            attempt.checkOpening()
            return startExec(config, session, attempt)
        }

        private fun connect(
            config: SshExecConfig,
            repository: JschHostKeyRepository,
            session: Session,
            resolved: Boolean,
            attempt: SshOpenAttempt,
        ) {
            val connectTimeout = attempt.timeoutMillis(config.connectTimeoutMillis)
            val threadFactory = if (resolved) session.threadFactory else null
            if (threadFactory != null) session.threadFactory = attempt.readerFactory(threadFactory)
            try {
                session.connect(connectTimeout)
            } catch (failure: JSchException) {
                throw connectFailure(config, repository, failure)
            } catch (failure: IOException) {
                throw SshTransportException.ConnectionFailed(failure)
            } finally {
                // The connected session must not retain the one-shot factories or their open slot.
                if (threadFactory != null) {
                    session.threadFactory = threadFactory
                    session.setSocketFactory(null)
                }
            }
        }

        private fun startExec(
            config: SshExecConfig,
            session: Session,
            attempt: SshOpenAttempt,
        ): SshExecTransport {
            val tail = DiagnosticTail(config.stderrTailBytes)
            val streams = mutableListOf<Closeable>()
            var channel: ChannelExec? = null
            var stderrThread: Thread? = null
            var started = false
            try {
                val exec = (session.openChannel("exec") as ChannelExec).also { channel = it }
                exec.setCommand(config.commandLine())
                exec.setInputStream(null)
                // Install JSch's pipes before connect so early remote output is not dropped.
                val stdout = exec.inputStream.also(streams::add)
                val stderr = exec.errStream.also(streams::add)
                val stdin = exec.outputStream.also(streams::add)
                stderrThread =
                    Thread({ drain(stderr, tail) }, "herdr-ssh-stderr").apply {
                        isDaemon = true
                        start()
                    }
                exec.connect(attempt.timeoutMillis(config.connectTimeoutMillis))
                attempt.checkOpening()
                return SshExecTransport(config, session, exec, stdout, stdin, tail, stderr, stderrThread)
                    .also { started = true }
            } catch (failure: JSchException) {
                throw SshTransportException.ConnectionFailed(failure)
            } catch (failure: IOException) {
                throw SshTransportException.ConnectionFailed(failure)
            } finally {
                if (!started) {
                    runCatching { channel?.disconnect() }
                    streams.forEach { runCatching { it.close() } }
                    stderrThread?.interrupt()
                }
            }
        }

        private fun drain(
            stderr: InputStream,
            tail: DiagnosticTail,
        ) {
            val buffer = ByteArray(STDERR_CHUNK_BYTES)
            try {
                stderr.use { stream ->
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        tail.append(buffer, count)
                    }
                }
            } catch (_: IOException) {
            }
        }

        private fun loadCredentials(
            jsch: JSch,
            session: Session,
            credentials: SshCredentials,
            provider: SshCredentialProvider?,
            resolved: Boolean,
            attempt: SshOpenAttempt,
        ) {
            val lease = credentialCallback(resolved) { provider?.let { checkNotNull(it.acquire()) } }
            try {
                attempt.checkOpening()
                when (val supplied = lease?.credentials ?: credentials) {
                    is SshCredentials.KeyFiles -> addCredentials(jsch, supplied, resolved, attempt)
                    is SshCredentials.Password -> credentialCallback(resolved) { setPassword(session, supplied) }
                }
            } finally {
                credentialCallback(resolved) { lease?.releaseCredentials() }
            }
        }

        @Suppress("TooGenericExceptionCaught")
        private inline fun <T> credentialCallback(
            resolved: Boolean,
            load: () -> T,
        ): T =
            try {
                load()
            } catch (failure: Throwable) {
                if (!resolved && (failure !is Exception || failure is CancellationException)) throw failure
                throw SshTransportException.AuthenticationFailed(cause = null)
            }

        private fun addCredentials(
            jsch: JSch,
            credentials: SshCredentials.KeyFiles,
            resolved: Boolean,
            attempt: SshOpenAttempt,
        ) {
            for (path in credentials.privateKeyPaths) {
                if (resolved) attempt.checkOpening()
                val passphrase = credentialCallback(resolved) { credentials.passphrase?.invoke() }
                if (resolved) attempt.checkOpening()
                credentialCallback(resolved) {
                    if (passphrase == null) {
                        jsch.addIdentity(path.toString())
                    } else {
                        jsch.addIdentity(path.toString(), passphrase)
                    }
                }
            }
            credentialCallback(resolved) {
                jsch.identityRepository = DiagnosticIdentityRepository(jsch.identityRepository)
            }
        }

        private fun setPassword(
            session: Session,
            credentials: SshCredentials.Password,
        ) {
            val password = credentials.secret()
            try {
                val encoded = String(password).toByteArray(Charsets.UTF_8)
                try {
                    session.setPassword(encoded)
                } finally {
                    encoded.fill(0)
                }
            } finally {
                password.fill('\u0000')
            }
        }

        private fun connectFailure(
            config: SshExecConfig,
            repository: JschHostKeyRepository,
            failure: JSchException,
        ): SshTransportException {
            val rejection = repository.rejection
            val reason =
                when (failure) {
                    is JSchUnknownHostKeyException -> SshTransportException.HostKeyRejected.Reason.UNKNOWN
                    is JSchChangedHostKeyException -> SshTransportException.HostKeyRejected.Reason.CHANGED
                    else -> null
                }
            if (reason != null && rejection != null) {
                return SshTransportException.HostKeyRejected(
                    host = config.host,
                    port = config.port,
                    fingerprint = rejection.key.fingerprint,
                    reason = reason,
                    cause = failure,
                )
            }
            val message = failure.message.orEmpty()
            val authentication = message.startsWith("Auth fail") || message.startsWith("Auth cancel")
            return if (authentication) {
                SshTransportException.AuthenticationFailed(failure)
            } else {
                SshTransportException.ConnectionFailed(failure)
            }
        }

        private const val STDERR_CHUNK_BYTES = 4096
        private const val EXIT_POLL_MILLIS = 10L
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}

private class DiagnosticIdentityRepository(
    private val loaded: IdentityRepository,
) : IdentityRepository by loaded {
    // JSch uses private key paths as identity names and includes those names in authentication logs.
    override fun getIdentities(): Vector<Identity> =
        Vector(
            loaded.identities.mapIndexed { index, identity ->
                object : Identity by identity {
                    override fun getName(): String = "private-key-${index + 1}"

                    override fun getSignature(
                        data: ByteArray,
                        algorithm: String,
                    ): ByteArray? = identity.getSignature(data, algorithm)
                }
            },
        )
}

/** Never answers an interactive prompt: a GUI, a service, or a test cannot supply one. */
private object HeadlessUserInfo : UserInfo {
    override fun getPassphrase(): String? = null

    override fun getPassword(): String? = null

    override fun promptPassword(message: String?): Boolean = false

    override fun promptPassphrase(message: String?): Boolean = false

    override fun promptYesNo(message: String?): Boolean = false

    override fun showMessage(message: String?): Unit = Unit
}

/** Applies [SshHostKeyVerification] during key exchange and remembers what it rejected. */
internal class JschHostKeyRepository(
    private val verification: SshHostKeyVerification,
    private val configuredEndpoint: Pair<String, Int>? = null,
) : HostKeyRepository {
    var rejection: Rejection? = null
        private set

    override fun check(
        host: String,
        key: ByteArray,
    ): Int {
        val endpoint = configuredEndpoint ?: parseKnownHostSpec(host)
        val observed = runCatching { SshHostKey.fromBlob(key) }.getOrNull()
        return if (endpoint == null || observed == null) {
            HostKeyRepository.NOT_INCLUDED
        } else {
            verify(endpoint, observed)
        }
    }

    private fun verify(
        endpoint: Pair<String, Int>,
        observed: SshHostKey,
    ): Int {
        val sameAlgorithm =
            verification.store
                .keys(endpoint.first, endpoint.second)
                .filter { it.algorithm == observed.algorithm }
        return when {
            sameAlgorithm.any { it == observed } -> {
                HostKeyRepository.OK
            }

            sameAlgorithm.isNotEmpty() -> {
                reject(observed, SshTransportException.HostKeyRejected.Reason.CHANGED)
            }

            verification.unknownKeyPolicy == UnknownHostKeyPolicy.REGISTER_ON_FIRST_USE -> {
                register(endpoint, observed)
            }

            else -> {
                reject(observed, SshTransportException.HostKeyRejected.Reason.UNKNOWN)
            }
        }
    }

    private fun register(
        endpoint: Pair<String, Int>,
        observed: SshHostKey,
    ): Int {
        val recorded = runCatching { verification.store.record(endpoint.first, endpoint.second, observed) }
        return if (recorded.isSuccess) {
            HostKeyRepository.OK
        } else {
            reject(observed, SshTransportException.HostKeyRejected.Reason.UNKNOWN)
        }
    }

    private fun reject(
        observed: SshHostKey,
        reason: SshTransportException.HostKeyRejected.Reason,
    ): Int {
        rejection = Rejection(observed, reason)
        return if (reason == SshTransportException.HostKeyRejected.Reason.CHANGED) {
            HostKeyRepository.CHANGED
        } else {
            HostKeyRepository.NOT_INCLUDED
        }
    }

    override fun add(
        hostkey: HostKey,
        ui: UserInfo?,
    ) {
        val endpoint = configuredEndpoint ?: parseKnownHostSpec(hostkey.host)
        val key =
            runCatching { Base64.getDecoder().decode(hostkey.key) }
                .getOrNull()
                ?.let { decoded -> runCatching { SshHostKey.fromBlob(decoded) }.getOrNull() }
        val register = verification.unknownKeyPolicy == UnknownHostKeyPolicy.REGISTER_ON_FIRST_USE
        if (endpoint != null && key != null && register) {
            runCatching { verification.store.record(endpoint.first, endpoint.second, key) }
        }
    }

    override fun remove(
        host: String?,
        type: String?,
    ): Unit = Unit

    override fun remove(
        host: String?,
        type: String?,
        key: ByteArray?,
    ): Unit = Unit

    override fun getKnownHostsRepositoryID(): String = "herdr-kt-ssh"

    /** A store has no endpoint enumeration, so JSch cannot be given every stored key. */
    override fun getHostKey(): Array<HostKey> = emptyArray()

    override fun getHostKey(
        host: String?,
        type: String?,
    ): Array<HostKey> {
        val endpoint = configuredEndpoint ?: host?.let { parseKnownHostSpec(it) } ?: return emptyArray()
        val hostSpec = configuredEndpoint?.let { (name, port) -> knownHostSpec(name, port) } ?: checkNotNull(host)
        return verification.store
            .keys(endpoint.first, endpoint.second)
            .filter { type == null || it.algorithm == type }
            .mapNotNull { key -> runCatching { HostKey(hostSpec, key.blob()) }.getOrNull() }
            .toTypedArray()
    }

    internal class Rejection(
        val key: SshHostKey,
        val reason: SshTransportException.HostKeyRejected.Reason,
    )
}

/** Splits the endpoint form JSch reports into a host and port. */
internal fun parseKnownHostSpec(spec: String): Pair<String, Int>? =
    when {
        spec.isEmpty() -> null
        spec.startsWith("[") -> parseBracketedSpec(spec)
        else -> spec to DEFAULT_SSH_PORT
    }

private fun parseBracketedSpec(spec: String): Pair<String, Int>? {
    val closing = spec.indexOf(']')
    if (closing <= 1) return null
    val host = spec.substring(1, closing)
    val remainder = spec.substring(closing + 1)
    return when {
        remainder.isEmpty() -> {
            host to DEFAULT_SSH_PORT
        }

        remainder.startsWith(":") -> {
            remainder
                .drop(1)
                .toIntOrNull()
                ?.takeIf { it in MIN_PORT..MAX_PORT }
                ?.let { host to it }
        }

        else -> {
            null
        }
    }
}

private const val MIN_PORT: Int = 1
private const val MAX_PORT: Int = 65535
