package jp.ydog.herdr.kt.transport.ssh

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.Logger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.sshd.common.config.keys.PublicKeyEntry
import org.apache.sshd.common.config.keys.PublicKeyEntryResolver
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.PublicKey
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

private const val HOST = "127.0.0.1"
private const val USER = "tester"
private const val VALID_KEY = "synthetic-key-path-a913"
private const val UNAUTHORIZED_KEY = "synthetic-unauthorized-key-path-7d4e"
private const val INVALID_KEY = "synthetic-invalid-key-path-0b97"
private const val MISSING_KEY = "synthetic-missing-key-path-707d"
private const val INVALID_CONTENT = "synthetic-invalid-key-material-9f3d"
private const val PASSPHRASE = "synthetic-key-passphrase-838c"
private const val WRONG_PASSPHRASE_MARKER = "synthetic-key-wrong-passphrase-46e2"
private const val LOGGER_CONTROL = "harmless caller logger control"
private const val STDOUT_CONTROL = "key diagnostics child completed"
private const val STDERR_CONTROL = "key diagnostics stderr control"
private const val MAX_CHILD_OUTPUT = 1_048_576

private enum class KeyCase(
    val loadFailure: Boolean = false,
) {
    UNENCRYPTED,
    ENCRYPTED,
    WRONG_PASSPHRASE(loadFailure = true),
    SECOND_KEY_INVALID(loadFailure = true),
    MISSING(loadFailure = true),
    SECOND_KEY_AUTHORIZED,
    ;

    fun markers(fixture: Path): List<Marker> =
        buildList {
            addKey(fixture.resolve(VALID_KEY))
            if (this@KeyCase == ENCRYPTED || this@KeyCase == WRONG_PASSPHRASE) {
                add(Marker(MarkerKind.PASSPHRASE, PASSPHRASE))
            }
            if (this@KeyCase == WRONG_PASSPHRASE) add(Marker(MarkerKind.PASSPHRASE, WRONG_PASSPHRASE_MARKER))
            if (this@KeyCase == SECOND_KEY_INVALID) {
                addPath(fixture.resolve(INVALID_KEY))
                add(Marker(MarkerKind.MATERIAL, INVALID_CONTENT))
            }
            if (this@KeyCase == MISSING) addPath(fixture.resolve(MISSING_KEY))
            if (this@KeyCase == SECOND_KEY_AUTHORIZED) addKey(fixture.resolve(UNAUTHORIZED_KEY))
        }
}

private enum class MarkerKind(
    val label: String,
) {
    PATH("full key path"),
    FILENAME("key filename"),
    MATERIAL("key material"),
    PASSPHRASE("key passphrase"),
}

private data class Marker(
    val kind: MarkerKind,
    val value: String,
)

private fun MutableList<Marker>.addPath(path: Path) {
    add(Marker(MarkerKind.PATH, path.toString()))
    add(Marker(MarkerKind.FILENAME, path.fileName.toString()))
}

private fun MutableList<Marker>.addKey(path: Path) {
    addPath(path)
    addAll(Files.readAllLines(path).filter { it.length >= 32 }.map { Marker(MarkerKind.MATERIAL, it) })
}

private enum class Sink(
    val label: String,
) {
    EXCEPTION("exception"),
    LOGGER("caller logger"),
    KNOWN_HOSTS("known_hosts"),
    OUTPUT("child stdout/stderr"),
    ;

    fun failure(kind: MarkerKind): String = "synthetic ${kind.label} reached $label"

    fun checkClean(
        markers: List<Marker>,
        text: String,
    ) {
        markers.firstOrNull { it.value in text }?.let { error(failure(it.kind)) }
    }
}

class SshKeyDiagnosticsTest {
    @Test
    fun unencryptedKeyStaysOutOfDiagnostics() = verify(KeyCase.UNENCRYPTED)

    @Test
    fun encryptedKeyAndPassphraseStayOutOfDiagnostics() = verify(KeyCase.ENCRYPTED)

    @Test
    fun wrongPassphraseStaysOutOfDiagnostics() = verify(KeyCase.WRONG_PASSPHRASE)

    @Test
    fun secondKeyLoadFailureStaysOutOfDiagnostics() = verify(KeyCase.SECOND_KEY_INVALID)

    @Test
    fun missingKeyLoadFailureStaysOutOfDiagnostics() = verify(KeyCase.MISSING)

    @Test
    fun selectsTheAuthorizedSecondKey() = verify(KeyCase.SECOND_KEY_AUTHORIZED)

    private fun verify(case: KeyCase) {
        val root = Files.createTempDirectory("herdr-key-diagnostics-")
        try {
            val home = Files.createDirectory(root.resolve("home"))
            val tmp = Files.createDirectory(root.resolve("tmp"))
            val fixture = Files.createDirectory(root.resolve("fixture"))
            val child =
                ProcessBuilder(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Duser.home=$home",
                    "-Djava.io.tmpdir=$tmp",
                    "-cp",
                    checkNotNull(System.getProperty("herdr.test.classpath")),
                    KeyDiagnosticsChild::class.java.name,
                    case.name,
                ).directory(fixture.toFile())
                    .apply {
                        environment().clear()
                        environment()["HOME"] = home.toString()
                        environment()["TMPDIR"] = tmp.toString()
                    }.start()
            try {
                val stdout = child.inputStream.capture()
                val stderr = child.errorStream.capture()
                CompletableFuture.allOf(stdout, stderr).get(60, SECONDS)
                assertTrue(child.waitFor(5, SECONDS), "isolated key diagnostics child did not exit")
                val out = stdout.join()
                val err = stderr.join()
                val leak =
                    Sink.entries
                        .flatMap { sink -> MarkerKind.entries.map(sink::failure) }
                        .firstOrNull { it in out || it in err }
                if (leak != null) fail(leak)
                assertEquals(0, child.exitValue(), "isolated key diagnostics child failed; output suppressed")
                assertTrue(STDOUT_CONTROL in out, "isolated child did not complete on stdout")
                assertTrue(STDERR_CONTROL in err, "isolated child stderr was not captured")
                val markers = case.markers(fixture)
                Sink.OUTPUT.checkClean(markers, out)
                Sink.OUTPUT.checkClean(markers, err)
            } finally {
                if (child.isAlive) {
                    child.destroyForcibly()
                    check(child.waitFor(5, SECONDS)) { "isolated key diagnostics child could not be stopped" }
                }
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun InputStream.capture(): CompletableFuture<String> =
        CompletableFuture.supplyAsync {
            val bytes = use { it.readNBytes(MAX_CHILD_OUTPUT + 1) }
            check(bytes.size <= MAX_CHILD_OUTPUT) { "isolated child output exceeded limit" }
            bytes.toString(Charsets.UTF_8)
        }
}

internal object KeyDiagnosticsChild {
    @JvmStatic
    fun main(args: Array<String>) =
        runBlocking {
            val case = KeyCase.valueOf(args.single())
            val fixture = Path.of("").toAbsolutePath()
            val keyPath = fixture.resolve(VALID_KEY)
            val passphrase = PASSPHRASE.takeIf { case == KeyCase.ENCRYPTED || case == KeyCase.WRONG_PASSPHRASE }
            val authorizedKey = writeKey(keyPath, passphrase)
            val valid = SshCredentials.KeyFiles(listOf(keyPath), passphrase?.let { { it.toByteArray() } })
            val supplierCalls = AtomicInteger()
            val rejected = rejectedCredentials(case, fixture, valid, supplierCalls)
            val accepted =
                if (case == KeyCase.SECOND_KEY_AUTHORIZED) {
                    SshCredentials.KeyFiles(listOf(fixture.resolve(UNAUTHORIZED_KEY), keyPath))
                } else {
                    valid
                }
            val markers = case.markers(fixture)
            val knownHosts = Files.createDirectory(fixture.resolve("sdk")).resolve("known_hosts")
            captureCallerLogs(markers) { logger ->
                val server =
                    EmbeddedSshServer.start(
                        fixture.resolve("server"),
                        authorizedKey = authorizedKey,
                        immediateOutput = byteArrayOf(42),
                    )
                server.use {
                    suspend fun reject() {
                        val user =
                            if (case.loadFailure || case == KeyCase.SECOND_KEY_AUTHORIZED) USER else "unauthorized-user"
                        checkRejected(config(server, knownHosts, rejected, user), server, markers, case.loadFailure)
                        if (case == KeyCase.SECOND_KEY_INVALID) {
                            check(supplierCalls.getAndSet(0) == 2) { "expected both key load attempts" }
                        }
                    }
                    reject()
                    if (case.loadFailure) {
                        check(Files.notExists(knownHosts, NOFOLLOW_LINKS)) { "key load failure created known_hosts" }
                    } else {
                        check(logger.records.any { it != LOGGER_CONTROL }) { "caller logger missed SSH rejection" }
                        checkKnownHosts(server, knownHosts, markers)
                    }
                    if (case == KeyCase.SECOND_KEY_AUTHORIZED) {
                        val singleAttempts = checkAccepted(config(server, knownHosts, valid, USER), server)
                        val pairAttempts = checkAccepted(config(server, knownHosts, accepted, USER), server)
                        check(pairAttempts > singleAttempts) { "SSH skipped the first key before success" }
                    } else {
                        checkAccepted(config(server, knownHosts, accepted, USER), server)
                    }
                    checkKnownHosts(server, knownHosts, markers)
                    if (case.loadFailure) {
                        reject()
                        checkKnownHosts(server, knownHosts, markers)
                    }
                }
            }
            println(STDOUT_CONTROL)
            System.err.println(STDERR_CONTROL)
        }

    private fun rejectedCredentials(
        case: KeyCase,
        fixture: Path,
        valid: SshCredentials.KeyFiles,
        supplierCalls: AtomicInteger,
    ): SshCredentials.KeyFiles =
        when (case) {
            KeyCase.UNENCRYPTED, KeyCase.ENCRYPTED -> {
                valid
            }

            KeyCase.WRONG_PASSPHRASE -> {
                SshCredentials.KeyFiles(valid.privateKeyPaths) { WRONG_PASSPHRASE_MARKER.toByteArray() }
            }

            KeyCase.SECOND_KEY_INVALID -> {
                val invalid = Files.writeString(fixture.resolve(INVALID_KEY), INVALID_CONTENT)
                SshCredentials.KeyFiles(valid.privateKeyPaths + invalid) {
                    supplierCalls.incrementAndGet()
                    byteArrayOf()
                }
            }

            KeyCase.MISSING -> {
                SshCredentials.KeyFiles(listOf(fixture.resolve(MISSING_KEY)))
            }

            KeyCase.SECOND_KEY_AUTHORIZED -> {
                val unauthorized = fixture.resolve(UNAUTHORIZED_KEY)
                writeKey(unauthorized, passphrase = null)
                SshCredentials.KeyFiles(listOf(unauthorized))
            }
        }

    private suspend fun captureCallerLogs(
        markers: List<Marker>,
        exercise: suspend (CapturingLogger) -> Unit,
    ) {
        val logger = CapturingLogger()
        val previous = JSch.getLogger()
        JSch.setLogger(logger)
        try {
            JSch.getLogger().log(Logger.INFO, LOGGER_CONTROL)
            exercise(logger)
            check(JSch.getLogger() === logger && LOGGER_CONTROL in logger.records) {
                "caller logger control was not captured"
            }
            check(logger.records.any { it != LOGGER_CONTROL }) { "caller logger missed SSH connection diagnostics" }
            logger.records.forEach { Sink.LOGGER.checkClean(markers, it) }
        } finally {
            JSch.setLogger(previous)
        }
    }

    private fun writeKey(
        path: Path,
        passphrase: String?,
    ): PublicKey {
        val key = KeyPair.genKeyPair(JSch(), KeyPair.RSA, 2048)
        try {
            Files.newOutputStream(path).use { key.writeOpenSSHv1PrivateKey(it, passphrase?.toByteArray()) }
            val publicLine =
                ByteArrayOutputStream().also { key.writePublicKey(it, "key-diagnostics") }.toString(Charsets.UTF_8)
            return PublicKeyEntry
                .parsePublicKeyEntry(publicLine)
                .resolvePublicKey(null, emptyMap<String, String>(), PublicKeyEntryResolver.IGNORING)
        } finally {
            key.dispose()
        }
    }

    private fun config(
        server: EmbeddedSshServer,
        knownHosts: Path,
        credentials: SshCredentials.KeyFiles,
        user: String,
    ): SshExecConfig =
        SshExecConfig(
            host = HOST,
            user = user,
            port = server.port,
            credentials = credentials,
            hostKeys =
                SshHostKeyVerification(KnownHostsFile.load(knownHosts), UnknownHostKeyPolicy.REGISTER_ON_FIRST_USE),
        )

    private suspend fun checkRejected(
        config: SshExecConfig,
        server: EmbeddedSshServer,
        markers: List<Marker>,
        loadFailure: Boolean,
    ) {
        val attempts = server.authenticationAttempts
        val commands = server.commandStarts
        val failure =
            checkNotNull(
                runCatching { withTimeout(10_000) { SshExecTransport.open(config).close() } }.exceptionOrNull(),
            ) { "expected SSH authentication failure" }
        val stack = failure.stackTraceToString()
        generateSequence(failure) { it.cause }.forEach {
            Sink.EXCEPTION.checkClean(markers, it.javaClass.name)
            Sink.EXCEPTION.checkClean(markers, it.message.orEmpty())
        }
        Sink.EXCEPTION.checkClean(markers, stack)
        check(failure is SshTransportException.AuthenticationFailed && failure.javaClass.name in stack) {
            "expected rendered AuthenticationFailed exception"
        }
        check(server.commandStarts == commands) { "rejected SSH credentials started a command" }
        if (loadFailure) {
            check(failure.cause == null && server.authenticationAttempts == attempts) {
                "expected failure before SSH authentication"
            }
        } else {
            check(server.authenticationAttempts > attempts) { "server did not evaluate the rejected key" }
        }
    }

    private suspend fun checkAccepted(
        config: SshExecConfig,
        server: EmbeddedSshServer,
    ): Int {
        val attempts = server.authenticationAttempts
        val commands = server.commandStarts
        withTimeout(10_000) {
            val transport = SshExecTransport.open(config)
            try {
                val byte = ByteArray(1)
                check(transport.read(byte) == 1 && byte[0] == 42.toByte()) {
                    "SSH key control did not receive exec output"
                }
            } finally {
                transport.close()
            }
        }
        check(server.commandStarts == commands + 1) { "SSH key control did not start an exec command" }
        return server.authenticationAttempts - attempts
    }

    private fun checkKnownHosts(
        server: EmbeddedSshServer,
        knownHosts: Path,
        markers: List<Marker>,
    ) {
        val key = server.hostKey
        val encoded = Base64.getEncoder().encodeToString(key.blob())
        val contents = Files.readString(knownHosts)
        Sink.KNOWN_HOSTS.checkClean(markers, contents)
        check(contents == "[$HOST]:${server.port} ${key.algorithm} $encoded\n") {
            "known_hosts was not the fixture's public host key"
        }
    }
}

private class CapturingLogger : Logger {
    val records = ConcurrentLinkedQueue<String>()

    override fun isEnabled(level: Int): Boolean = true

    override fun log(
        level: Int,
        message: String,
    ) {
        records.add(message)
    }

    override fun log(
        level: Int,
        message: String,
        cause: Throwable,
    ) {
        log(level, message)
        log(level, cause.stackTraceToString())
    }
}
