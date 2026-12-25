package jp.ydog.herdr.kt.transport.ssh

import org.apache.sshd.common.SshConstants
import org.apache.sshd.common.config.keys.PublicKeyEntry
import org.apache.sshd.common.io.IoSession
import org.apache.sshd.common.session.Session
import org.apache.sshd.common.util.buffer.Buffer
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.auth.pubkey.PublickeyAuthenticator
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.command.CommandFactory
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.session.ServerSessionImpl
import org.apache.sshd.server.session.ServerUserAuthService
import org.apache.sshd.server.session.ServerUserAuthServiceFactory
import org.apache.sshd.server.session.SessionFactory
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.GeneralSecurityException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.writeBytes

/** A user key generated for one test, with its PKCS#8 PEM file and the public half the server authorizes. */
internal class TestSshKey(
    private val root: Path,
) {
    private val pair: KeyPair =
        KeyPairGenerator
            .getInstance("RSA")
            .apply { initialize(KEY_BITS) }
            .generateKeyPair()

    val privateKeyPath: Path = root.resolve("id_rsa").also { it.writeBytes(pem(pair)) }
    val publicKey: PublicKey = pair.public

    private fun pem(keyPair: KeyPair): ByteArray {
        val body =
            Base64
                .getMimeEncoder(LINE_LENGTH, "\n".toByteArray())
                .encodeToString(keyPair.private.encoded)
        return listOf("-----BEGIN PRIVATE KEY-----", body, "-----END PRIVATE KEY-----", "")
            .joinToString("\n")
            .toByteArray()
    }

    companion object {
        private const val KEY_BITS = 2048
        private const val LINE_LENGTH = 64
    }
}

internal fun sshHostKeyOf(publicKey: PublicKey): SshHostKey {
    val fields = PublicKeyEntry.toString(publicKey).split(' ')
    return SshHostKey.fromBlob(Base64.getDecoder().decode(fields[1]))
}

/**
 * An ephemeral in-process SSH server for transport tests.
 *
 * Each instance binds `127.0.0.1` on a free port and generates its own host key in [root]. The exec request is
 * answered by running [command] as a local child process, so tests observe real standard output, standard input,
 * standard error, and exit status without a PTY. Instances never read a real SSH key, a real `known_hosts` file, or
 * a shared system sshd.
 */
internal class EmbeddedSshServer private constructor(
    val port: Int,
    val hostKey: SshHostKey,
    val hostPublicKey: PublicKey,
    private val state: State,
    private val server: SshServer,
) : AutoCloseable {
    /** The exec command lines the client requested, in arrival order. */
    val commands: List<String> get() = state.commands.toList()

    /** Whether any exec request arrived together with a PTY request or a TERM variable. */
    val ptyRequested: Boolean get() = state.ptyRequested.get()

    /** How many authentication attempts the server evaluated. */
    val authenticationAttempts: Int get() = state.authenticationAttempts.get()

    val userAuthServiceRequests: Int get() = state.userAuthServiceRequests.get()
    val authMethods: List<String> get() = state.authMethods.toList()

    /** How many exec requests started. */
    val commandStarts: Int get() = state.commandStarts.get()

    fun activeSessions(): Int = server.activeSessions.size

    fun rekey(timeoutMillis: Long) {
        server.activeSessions
            .single()
            .reExchangeKeys()
            .verify(timeoutMillis)
    }

    fun awaitNoActiveSessions(timeoutMillis: Long) {
        val deadline = System.nanoTime() + timeoutMillis * NANOS_PER_MILLI
        while (activeSessions() > 0) {
            check(System.nanoTime() < deadline) { "SSH session did not close within $timeoutMillis ms" }
            Thread.sleep(POLL_MILLIS)
        }
    }

    override fun close() {
        state.processes.forEach { it.destroyForcibly() }
        runCatching { server.stop(true) }
        state.processes.forEach { process ->
            runCatching { process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) }
            process.destroyForcibly()
        }
    }

    internal class State {
        val commands = ConcurrentLinkedQueue<String>()
        val processes = ConcurrentLinkedQueue<Process>()
        val authenticationAttempts = AtomicInteger()
        val userAuthServiceRequests = AtomicInteger()
        val authMethods = ConcurrentLinkedQueue<String>()
        val commandStarts = AtomicInteger()
        val ptyRequested = AtomicBoolean()
    }

    companion object {
        fun start(
            root: Path,
            command: List<String> = emptyList(),
            authorizedKey: PublicKey? = null,
            password: String? = null,
            user: String = "tester",
            immediateOutput: ByteArray? = null,
            port: Int = 0,
            observeAuthentication: Boolean = false,
        ): EmbeddedSshServer {
            Files.createDirectories(root)
            val state = State()
            val sshd = SshServer.setUpDefaultServer()
            sshd.host = "127.0.0.1"
            sshd.port = port
            if (observeAuthentication) {
                sshd.sessionFactory =
                    object : SessionFactory(sshd) {
                        override fun doCreateSession(ioSession: IoSession): ServerSessionImpl =
                            object : ServerSessionImpl(sshd, ioSession) {
                                override fun handleServiceRequest(
                                    service: String,
                                    buffer: Buffer,
                                ): Boolean {
                                    if (service == "ssh-userauth") state.userAuthServiceRequests.incrementAndGet()
                                    return super.handleServiceRequest(service, buffer)
                                }
                            }
                    }
                sshd.serviceFactories =
                    SshServer.DEFAULT_SERVICE_FACTORIES.map { factory ->
                        if (factory.name != "ssh-userauth") {
                            factory
                        } else {
                            object : ServerUserAuthServiceFactory() {
                                override fun create(session: Session): ServerUserAuthService =
                                    object : ServerUserAuthService(session) {
                                        override fun process(
                                            cmd: Int,
                                            buffer: Buffer,
                                        ) {
                                            if (cmd == SshConstants.SSH_MSG_USERAUTH_REQUEST.toInt()) {
                                                val position = buffer.rpos()
                                                try {
                                                    buffer.string
                                                    buffer.string
                                                    state.authMethods.add(buffer.string)
                                                } finally {
                                                    buffer.rpos(position)
                                                }
                                            }
                                            super.process(cmd, buffer)
                                        }
                                    }
                            }
                        }
                    }
            }
            val hostKeyProvider =
                SimpleGeneratorHostKeyProvider(root.resolve("hostkey")).apply {
                    algorithm = "RSA"
                    keySize = HOST_KEY_BITS
                    isOverwriteAllowed = true
                    setStrictFilePermissions(false)
                }
            sshd.keyPairProvider = hostKeyProvider
            authorizedKey?.let { expected ->
                sshd.publickeyAuthenticator =
                    PublickeyAuthenticator { username, given, _ ->
                        state.authenticationAttempts.incrementAndGet()
                        username == user && given.encoded.contentEquals(expected.encoded)
                    }
            }
            password?.let { expected ->
                sshd.passwordAuthenticator =
                    PasswordAuthenticator { username, given, _ ->
                        state.authenticationAttempts.incrementAndGet()
                        username == user && given == expected
                    }
            }
            sshd.commandFactory =
                CommandFactory { channel, requested ->
                    state.commands += requested
                    val environment = channel.environment
                    if (environment.ptyModes.isNotEmpty() || environment.env.containsKey(Environment.ENV_TERM)) {
                        state.ptyRequested.set(true)
                    }
                    state.commandStarts.incrementAndGet()
                    if (immediateOutput == null) {
                        ChildProcessCommand(command, root, state)
                    } else {
                        ImmediateOutputCommand(immediateOutput)
                    }
                }
            sshd.start()
            val publicKey =
                try {
                    hostKeyProvider.loadKeys(null).first().public
                } catch (failure: GeneralSecurityException) {
                    sshd.stop(true)
                    throw failure
                }
            return EmbeddedSshServer(sshd.port, sshHostKeyOf(publicKey), publicKey, state, sshd)
        }

        private const val HOST_KEY_BITS = 2048
        private const val POLL_MILLIS = 10L
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}

/** Writes [payload] to standard output as soon as the exec request starts, without a child process. */
private class ImmediateOutputCommand(
    private val payload: ByteArray,
) : Command {
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private var callback: ExitCallback? = null
    private var worker: Thread? = null

    override fun setInputStream(inputStream: InputStream) {
        input = inputStream
    }

    override fun setOutputStream(outputStream: OutputStream) {
        output = outputStream
    }

    override fun setErrorStream(errorStream: OutputStream): Unit = Unit

    override fun setExitCallback(exitCallback: ExitCallback) {
        callback = exitCallback
    }

    override fun start(
        channel: ChannelSession,
        environment: Environment,
    ) {
        worker =
            Thread(
                {
                    try {
                        output?.write(payload)
                        output?.flush()
                        input?.copyTo(java.io.OutputStream.nullOutputStream())
                    } catch (_: java.io.IOException) {
                    }
                    callback?.onExit(0)
                },
                "herdr-test-ssh-immediate",
            ).apply {
                isDaemon = true
                start()
            }
    }

    override fun destroy(channel: ChannelSession) {
        worker?.interrupt()
    }
}

/** Runs one child process and copies bytes between it and the SSH channel. */
private class ChildProcessCommand(
    private val argv: List<String>,
    private val workingDirectory: Path,
    private val state: EmbeddedSshServer.State,
) : Command {
    private var process: Process? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private var error: OutputStream? = null
    private var callback: ExitCallback? = null
    private val workers = mutableListOf<Thread>()

    override fun setInputStream(inputStream: InputStream) {
        input = inputStream
    }

    override fun setOutputStream(outputStream: OutputStream) {
        output = outputStream
    }

    override fun setErrorStream(errorStream: OutputStream) {
        error = errorStream
    }

    override fun setExitCallback(exitCallback: ExitCallback) {
        callback = exitCallback
    }

    override fun start(
        channel: ChannelSession,
        environment: Environment,
    ) {
        val builder = ProcessBuilder(argv)
        builder.directory(workingDirectory.toFile())
        val child = builder.start()
        process = child
        state.processes += child
        pump(child.inputStream, output, "out")
        pump(child.errorStream, error, "err")
        pump(input, child.outputStream, "in")
        val waiter =
            Thread(
                {
                    val status = runCatching { child.waitFor() }.getOrDefault(EXIT_UNAVAILABLE)
                    callback?.onExit(status)
                    workers.forEach { it.interrupt() }
                },
                "herdr-test-ssh-exit",
            ).apply { isDaemon = true }
        waiter.start()
    }

    override fun destroy(channel: ChannelSession) {
        process?.destroyForcibly()
        workers.forEach { it.interrupt() }
    }

    private fun pump(
        source: InputStream?,
        target: OutputStream?,
        name: String,
    ) {
        if (source == null || target == null) return
        val worker =
            Thread(
                {
                    val buffer = ByteArray(BUFFER_BYTES)
                    try {
                        while (true) {
                            val count = source.read(buffer)
                            if (count < 0) break
                            target.write(buffer, 0, count)
                            target.flush()
                        }
                    } catch (_: java.io.IOException) {
                    } finally {
                        runCatching { target.close() }
                        runCatching { source.close() }
                    }
                },
                "herdr-test-ssh-$name",
            ).apply { isDaemon = true }
        workers += worker
        worker.start()
    }

    private companion object {
        private const val BUFFER_BYTES = 8192
        private const val EXIT_UNAVAILABLE = -1
    }
}
