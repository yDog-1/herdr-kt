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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.Vector
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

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

    /** Opens an SSH exec channel without a PTY. */
    public companion object {
        /**
         * Connects to the configured server, verifies its host key, authenticates, and starts the remote command.
         *
         * Throws [SshTransportException.HostKeyRejected] before authentication when host key verification fails,
         * [SshTransportException.AuthenticationFailed] when a credential cannot be loaded or none is accepted, and
         * [SshTransportException.ConnectionFailed] for any other connection failure.
         * Credential loading failures omit the original exception and its details.
         */
        public suspend fun open(config: SshExecConfig): SshExecTransport =
            suspendCancellableCoroutine { continuation ->
                val session = AtomicReference<Session?>(null)
                val worker =
                    Thread(
                        {
                            runCatching { start(config, session) }
                                .onFailure { failure ->
                                    session.get()?.let { runCatching { it.disconnect() } }
                                    if (!continuation.isCancelled) {
                                        continuation.resumeWith(Result.failure(failure))
                                    }
                                }.onSuccess { transport ->
                                    val delivered =
                                        !continuation.isCancelled &&
                                            runCatching { continuation.resume(transport) }.isSuccess
                                    if (!delivered) runCatching { transport.close() }
                                }
                        },
                        "herdr-ssh-connect",
                    ).apply {
                        isDaemon = true
                        start()
                    }
                continuation.invokeOnCancellation {
                    session.get()?.let { runCatching { it.disconnect() } }
                }
            }

        private fun start(
            config: SshExecConfig,
            currentSession: AtomicReference<Session?>,
        ): SshExecTransport {
            val repository = JschHostKeyRepository(config.hostKeys)
            val jsch = JSch()
            addCredentials(jsch, config.credentials)
            jsch.hostKeyRepository = repository
            val session =
                jsch.getSession(config.user, config.host, config.port).apply {
                    setConfig("StrictHostKeyChecking", "yes")
                    setConfig("PreferredAuthentications", "publickey,password")
                    userInfo = HeadlessUserInfo
                }
            currentSession.set(session)
            setPassword(session, config.credentials)
            try {
                session.connect(config.connectTimeoutMillis)
            } catch (failure: JSchException) {
                session.disconnect()
                throw connectFailure(config, repository, failure)
            } catch (failure: IOException) {
                session.disconnect()
                throw SshTransportException.ConnectionFailed(failure)
            }
            return startExec(config, session)
        }

        private fun startExec(
            config: SshExecConfig,
            session: Session,
        ): SshExecTransport {
            val tail = DiagnosticTail(config.stderrTailBytes)
            var stderrThread: Thread? = null
            try {
                val channel = session.openChannel("exec") as ChannelExec
                channel.setCommand(config.commandLine())
                channel.setInputStream(null)
                // JSch installs these pipes in getInputStream()/getErrStream(), and it drops bytes that arrive
                // before they exist. Take them before connect() so early remote output and diagnostics survive.
                val stdout = channel.inputStream
                val stderr = channel.errStream
                val stdin = channel.outputStream
                stderrThread =
                    Thread({ drain(stderr, tail) }, "herdr-ssh-stderr").apply {
                        isDaemon = true
                        start()
                    }
                channel.connect(config.connectTimeoutMillis)
                return SshExecTransport(
                    config = config,
                    session = session,
                    channel = channel,
                    input = stdout,
                    output = stdin,
                    stderrTail = tail,
                    stderrStream = stderr,
                    stderrThread = stderrThread,
                )
            } catch (failure: JSchException) {
                abortStart(stderrThread, session, failure)
            } catch (failure: IOException) {
                abortStart(stderrThread, session, failure)
            }
        }

        private fun abortStart(
            stderrThread: Thread?,
            session: Session,
            failure: Exception,
        ): Nothing {
            stderrThread?.interrupt()
            session.disconnect()
            throw SshTransportException.ConnectionFailed(failure)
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

        private fun addCredentials(
            jsch: JSch,
            credentials: SshCredentials,
        ) {
            if (credentials !is SshCredentials.KeyFiles) return
            for (path in credentials.privateKeyPaths) {
                loadCredential {
                    val passphrase = credentials.passphrase?.invoke()
                    if (passphrase == null) {
                        jsch.addIdentity(path.toString())
                    } else {
                        jsch.addIdentity(path.toString(), passphrase)
                    }
                }
            }
            jsch.identityRepository = DiagnosticIdentityRepository(jsch.identityRepository)
        }

        private fun setPassword(
            session: Session,
            credentials: SshCredentials,
        ) {
            if (credentials !is SshCredentials.Password) return
            val password = loadCredential { credentials.secret() }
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

        @Suppress("TooGenericExceptionCaught")
        private inline fun <T> loadCredential(load: () -> T): T =
            try {
                load()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                throw SshTransportException.AuthenticationFailed(cause = null)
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
    // JSch may log identity names during authentication. Its file loader names them after the private key paths.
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
) : HostKeyRepository {
    var rejection: Rejection? = null
        private set

    override fun check(
        host: String,
        key: ByteArray,
    ): Int {
        val endpoint = parseKnownHostSpec(host)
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
        val endpoint = parseKnownHostSpec(hostkey.host)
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
        val endpoint = host?.let { parseKnownHostSpec(it) } ?: return emptyArray()
        return verification.store
            .keys(endpoint.first, endpoint.second)
            .filter { type == null || it.algorithm == type }
            .mapNotNull { key -> runCatching { HostKey(host, key.blob()) }.getOrNull() }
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
