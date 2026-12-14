package jp.ydog.herdr.kt.transport.ssh

import org.junit.Assume.assumeTrue
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.fail

/** Names the pinned Core executable the dedicated-server E2E test runs. */
internal const val SSH_E2E_CORE_VARIABLE: String = "HERDR_SSH_E2E_CORE"

/** SHA-256 of the pinned official Core v0.1.23 Linux x86_64 executable. */
internal const val PINNED_CORE_SHA256: String =
    "10efdba04b80f46be9c13a68fc28f9293084456f778f60c49f1ed0e4e6eedbee"

/** The Core version the pinned executable reports. */
internal const val PINNED_CORE_VERSION: String = "0.1.23"

/** Method count of the pinned OpenRPC schema (`schema/hc.openrpc.json`). */
internal const val PINNED_SCHEMA_METHOD_COUNT: Int = 36

/** The external tools one dedicated server needs, resolved from PATH. */
internal data class SshE2eSetup(
    val coreExecutable: Path,
    val sshd: Path,
    val sshKeygen: Path,
) {
    companion object {
        /**
         * Returns the tools the E2E test needs, or skips the test when the environment cannot supply them.
         *
         * A binary at [SSH_E2E_CORE_VARIABLE] must be the pinned official executable; a different SHA-256 fails the
         * test instead of skipping, because the operator named that binary for a pinned-Core run.
         */
        fun require(): SshE2eSetup {
            val configured = System.getenv(SSH_E2E_CORE_VARIABLE)?.takeIf { it.isNotBlank() }
            assumeTrue(
                "Set $SSH_E2E_CORE_VARIABLE to the pinned Herdr Core executable to run the SSH E2E test",
                configured != null,
            )
            val core = Paths.get(configured!!).toAbsolutePath().normalize()
            assumeTrue("$SSH_E2E_CORE_VARIABLE is not an executable file: $core", Files.isExecutable(core))
            assertEquals(
                PINNED_CORE_SHA256,
                sha256(core),
                "$SSH_E2E_CORE_VARIABLE is not the pinned official Core v0.1.23 executable",
            )
            val sshd = findOnPath("sshd")
            assumeTrue("sshd is not on PATH", sshd != null)
            val keygen = findOnPath("ssh-keygen")
            assumeTrue("ssh-keygen is not on PATH", keygen != null)
            assumeTrue("The SSH E2E test needs a user name", !System.getProperty("user.name").isNullOrBlank())
            return SshE2eSetup(core, sshd!!, keygen!!)
        }

        /** Resolves one executable from PATH, ignoring relative entries. */
        fun findOnPath(name: String): Path? =
            System
                .getenv("PATH")
                .orEmpty()
                .split(File.pathSeparatorChar)
                .asSequence()
                .filter { it.startsWith("/") }
                .map { Paths.get(it, name) }
                .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
                ?.toAbsolutePath()
                ?.normalize()

        /** Returns the lowercase hex SHA-256 of [path]. */
        fun sha256(path: Path): String {
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(path).use { input ->
                val buffer = ByteArray(SHA_CHUNK_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        private const val SHA_CHUNK_BYTES = 1 shl 16
    }
}

/**
 * A dedicated OpenSSH server for the Core E2E test.
 *
 * One instance owns a temporary root, a generated ed25519 host key and client keys, an `authorized_keys` file, a
 * wrapper script that pins the isolated Core environment, and one `sshd -D` process on `127.0.0.1`. It never reads
 * the developer's SSH configuration, keys, or `known_hosts`. [close] stops the Core server, terminates sshd, checks
 * that the port is closed, and deletes the root.
 */
internal class DedicatedSshd private constructor(
    private val root: Path,
    private val coreExecutable: Path,
    private val sshdProcess: Process,
    private val sshdLog: Path,
    private val isolatedEnvironment: Map<String, String>,
    val port: Int,
    val host: String = HOST,
    val user: String,
    val hostKey: SshHostKey,
    val hostKeyFingerprint: String,
    val clientKey: Path,
    val unauthorizedClientKey: Path,
    val wrapper: Path,
    val knownHostsPath: Path,
) : AutoCloseable {
    /** Builds a transport config for this server, running [remoteCommand] through the configured SSH server. */
    fun config(
        verification: SshHostKeyVerification,
        remoteCommand: List<String> = listOf(wrapper.toString()),
        credentials: SshCredentials = SshCredentials.KeyFiles(listOf(clientKey)),
    ): SshExecConfig =
        SshExecConfig(
            host = HOST,
            user = user,
            port = port,
            credentials = credentials,
            hostKeys = verification,
            remoteCommand = remoteCommand,
        )

    /** The live sshd child processes: one session's sshd child, its shell, and the remote command. */
    fun activeProcesses(): List<ProcessHandle> = sshdProcess.descendants().filter { it.isAlive }.toList()

    /**
     * Waits until no session process is left, failing on a leak.
     *
     * The sshd descendants cover the session child and its current children. [sessionProcesses] also covers a remote
     * command that outlived the sshd child that started it, which is exactly the leak a killed session can leave.
     */
    fun awaitNoSessions(timeoutMillis: Long = SESSION_CLOSE_MILLIS) {
        val deadline = System.nanoTime() + timeoutMillis * NANOS_PER_MILLI
        while (true) {
            val live = sessionHandles()
            if (live.isEmpty()) return
            if (System.nanoTime() >= deadline) {
                fail(
                    "session processes survived $timeoutMillis ms: " +
                        live.map { it.info().commandLine().orElse(it.pid().toString()) },
                )
            }
            Thread.sleep(POLL_MILLIS)
        }
    }

    private fun sessionHandles(): List<ProcessHandle> = (activeProcesses() + connectProcesses()).distinctBy { it.pid() }

    /**
     * The remote `hc connect` bridges, which must exit when their connection does.
     *
     * The Core server, its `hold` helper, and the terminals it keeps alive also carry `HC_SESSION`; they are
     * supposed to outlive a connection and are stopped by the Core server shutdown, not counted as a leak here.
     */
    private fun connectProcesses(): List<ProcessHandle> = sessionProcesses().filter(::isConnectBridge)

    private fun isConnectBridge(handle: ProcessHandle): Boolean {
        if (handle.info().command().orElse("") != coreExecutable.toString()) return false
        return handle
            .info()
            .arguments()
            .orElse(emptyArray())
            .firstOrNull() == "connect"
    }

    /** Kills the current session from the server side, as a dropped connection would. */
    fun disconnectSessions() {
        val live = activeProcesses()
        check(live.isNotEmpty()) { "no sshd session process to disconnect" }
        live.forEach { it.destroyForcibly() }
        awaitNoSessions()
    }

    /**
     * Stops the isolated Core server for this test, returning whether one was running.
     *
     * `hc server status` starts a server when none runs, so presence is read from the session socket and from
     * processes that carry this session's `HC_SESSION`. A retried `server stop` reports `stopped: false` when the
     * server already exited after its last holder was killed, so the process scan, not that flag, is the evidence.
     */
    fun stopCoreServerIfRunning(): Boolean {
        if (sessionProcesses().isEmpty() && !Files.exists(sessionSocket())) return false
        val stop = runCore("server", "stop")
        check(stop.exitCode == 0) { "Core server stop failed: ${stop.stderr}" }
        awaitSessionProcessesGone()
        // The process scan is the evidence that no server is left; a socket file can outlive an abrupt server exit.
        Files.deleteIfExists(sessionSocket())
        return true
    }

    /** Live processes whose environment names this test's isolated session. */
    fun sessionProcesses(): List<ProcessHandle> =
        ProcessHandle
            .allProcesses()
            .filter { handle ->
                val environ = runCatching { Files.readAllBytes(environPath(handle.pid())) }.getOrNull()
                environ != null && environNamesSession(environ)
            }.toList()

    private fun environPath(pid: Long): Path = Paths.get("/proc", pid.toString(), "environ")

    private fun environNamesSession(environ: ByteArray): Boolean {
        val wanted = "HC_SESSION=" + isolatedEnvironment.getValue("HC_SESSION")
        return environ.decodeToString().split('\u0000').any { it == wanted }
    }

    private fun awaitSessionProcessesGone() {
        val deadline = System.nanoTime() + SESSION_CLOSE_MILLIS * NANOS_PER_MILLI
        while (true) {
            val live = sessionProcesses()
            if (live.isEmpty()) return
            if (System.nanoTime() >= deadline) {
                live.forEach { it.destroyForcibly() }
                fail("Core processes survived stop: " + live.map { it.pid() })
            }
            Thread.sleep(POLL_MILLIS)
        }
    }

    private fun sessionSocket(): Path =
        Paths
            .get(isolatedEnvironment.getValue("XDG_RUNTIME_DIR"), "herdr-core")
            .resolve(isolatedEnvironment.getValue("HC_SESSION") + ".sock")

    /** Runs the pinned binary with the isolated environment, as the wrapper does. */
    fun runCore(vararg arguments: String): CommandResult =
        runCommand(listOf(coreExecutable.toString()) + arguments, isolatedEnvironment, COMMAND_SECONDS)

    /** Returns the sshd log, for a failure message. */
    fun logTail(): String = runCatching { Files.readString(sshdLog) }.getOrElse { "<no sshd log>" }

    /**
     * Fails when sshd accepted authentication or started a command.
     *
     * `hc server status` starts a server, so the sshd log is the evidence that a rejected connection never reached
     * the remote command.
     */
    fun assertNoSessionStarted() {
        val log = logTail()
        check("Accepted publickey" !in log) { "sshd accepted a rejected connection:\n$log" }
        check("Starting session" !in log) { "sshd started a command for a rejected connection:\n$log" }
    }

    override fun close() {
        var failure: Throwable? = null
        try {
            stopCoreServerIfRunning()
        } catch (error: Throwable) {
            failure = error
        }
        try {
            activeProcesses().forEach { it.destroyForcibly() }
            if (sshdProcess.isAlive) {
                sshdProcess.destroy()
                if (!sshdProcess.waitFor(SHUTDOWN_SECONDS, TimeUnit.SECONDS)) sshdProcess.destroyForcibly()
                sshdProcess.waitFor(SHUTDOWN_SECONDS, TimeUnit.SECONDS)
            }
            check(!sshdProcess.isAlive) { "sshd on port $port survived shutdown" }
            val survivors = sessionProcesses()
            check(survivors.isEmpty()) { "Core processes survived cleanup: " + survivors.map { it.pid() } }
            check(!portAcceptsConnections()) { "sshd still accepts connections on port $port" }
        } catch (error: Throwable) {
            if (failure == null) failure = error else failure.addSuppressed(error)
        } finally {
            val removed = root.toFile().deleteRecursively()
            if (failure == null && (!removed || Files.exists(root))) {
                failure = IllegalStateException("temp root $root survived cleanup")
            }
        }
        failure?.let { throw it }
    }

    private fun portAcceptsConnections(): Boolean =
        try {
            Socket().use { it.connect(InetSocketAddress(InetAddress.getByName(HOST), port), PROBE_TIMEOUT_MILLIS) }
            true
        } catch (_: IOException) {
            false
        }

    companion object {
        private const val HOST = "127.0.0.1"
        private const val SETENV_MARKER = "HERDR_SSH_E2E_SETENV"
        private const val POLL_MILLIS = 25L
        private const val PROBE_TIMEOUT_MILLIS = 200
        private const val START_TIMEOUT_MILLIS = 15_000L
        private const val SESSION_CLOSE_MILLIS = 10_000L
        private const val COMMAND_SECONDS = 15L
        private const val SHUTDOWN_SECONDS = 10L
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val KEY_COMMENT = "herdr-kt-ssh-e2e"
        private const val START_ATTEMPTS = 3
        private val TEMP_PARENT: Path = Paths.get("/tmp")

        /** Starts one dedicated sshd and its isolated Core tree. */
        fun start(
            setup: SshE2eSetup,
            requestedPort: Int? = null,
        ): DedicatedSshd {
            val root = Files.createTempDirectory(TEMP_PARENT, "hse-").toAbsolutePath()
            var process: Process? = null
            try {
                Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx------"))
                val environment = isolatedEnvironment(root)
                generateKeys(setup.sshKeygen, root)
                val hostKeyFile = root.resolve("host_ed25519")
                val (hostKey, fingerprint) = hostKeyIdentity(setup.sshKeygen, hostKeyFile)
                val marker = marker()
                val wrapper = writeWrapper(root, environment, setup.coreExecutable, marker)
                val log = root.resolve("sshd.log")
                val (started, port) =
                    startListening(setup.sshd, root, hostKeyFile, log, requestedPort, marker)
                process = started
                return DedicatedSshd(
                    root = root,
                    coreExecutable = setup.coreExecutable,
                    sshdProcess = started,
                    sshdLog = log,
                    isolatedEnvironment = environment,
                    port = port,
                    user = System.getProperty("user.name"),
                    hostKey = hostKey,
                    hostKeyFingerprint = fingerprint,
                    clientKey = root.resolve("client_ed25519"),
                    unauthorizedClientKey = root.resolve("client_unauthorized_ed25519"),
                    wrapper = wrapper,
                    knownHostsPath = root.resolve("known_hosts"),
                )
            } catch (failure: Throwable) {
                process?.destroyForcibly()
                root.toFile().deleteRecursively()
                throw failure
            }
        }

        private fun isolatedEnvironment(root: Path): Map<String, String> {
            val remote = Files.createDirectories(root.resolve("remote"))
            val home = Files.createDirectories(remote.resolve("home"))
            return linkedMapOf(
                "PATH" to "/usr/bin:/bin",
                "HOME" to home.toString(),
                "XDG_RUNTIME_DIR" to Files.createDirectories(remote.resolve("run")).toString(),
                "XDG_STATE_HOME" to Files.createDirectories(remote.resolve("state")).toString(),
                "XDG_CONFIG_HOME" to Files.createDirectories(remote.resolve("config")).toString(),
                "XDG_CACHE_HOME" to Files.createDirectories(remote.resolve("cache")).toString(),
                "XDG_DATA_HOME" to Files.createDirectories(remote.resolve("data")).toString(),
                "HC_SESSION" to "test-" + randomHex(8),
            )
        }

        private fun generateKeys(
            keygen: Path,
            root: Path,
        ) {
            generateKey(keygen, root.resolve("host_ed25519"))
            generateKey(keygen, root.resolve("client_ed25519"))
            generateKey(keygen, root.resolve("client_unauthorized_ed25519"))
            Files.copy(root.resolve("client_ed25519.pub"), root.resolve("authorized_keys"))
        }

        private fun writeSshdConfig(
            sshd: Path,
            root: Path,
            port: Int,
            hostKeyFile: Path,
            marker: String,
        ): Path {
            val config = root.resolve("sshd_config")
            Files.writeString(config, sshdConfig(port, root, hostKeyFile, marker))
            val syntax = runCommand(listOf(sshd.toString(), "-t", "-f", config.toString()))
            check(syntax.exitCode == 0) { "sshd rejected the test configuration: ${syntax.stderr}" }
            return config
        }

        /**
         * Starts sshd on a free port, retrying only a lost port race.
         *
         * A probed port is free only until sshd binds it, so another process can take it first. Any other startup
         * failure is a harness defect and is reported at once.
         */
        private fun startListening(
            sshd: Path,
            root: Path,
            hostKeyFile: Path,
            log: Path,
            requestedPort: Int?,
            marker: String,
        ): Pair<Process, Int> {
            val attempts = if (requestedPort == null) START_ATTEMPTS else 1
            var last: Throwable? = null
            repeat(attempts) {
                val port = requestedPort ?: freePort()
                val attempt = runCatching { listenOnce(sshd, root, port, hostKeyFile, log, marker) }
                attempt.getOrNull()?.let { return it }
                val failure = attempt.exceptionOrNull() ?: IllegalStateException("sshd did not start")
                last = failure
                if (!isPortRace(failure)) throw failure
            }
            throw last ?: IllegalStateException("sshd did not start on $HOST")
        }

        private fun listenOnce(
            sshd: Path,
            root: Path,
            port: Int,
            hostKeyFile: Path,
            log: Path,
            marker: String,
        ): Pair<Process, Int> {
            val config = writeSshdConfig(sshd, root, port, hostKeyFile, marker)
            val process = startSshd(sshd, config, log)
            try {
                awaitListening(process, port, log)
                return process to port
            } catch (failure: Throwable) {
                process.destroyForcibly()
                process.waitFor(SHUTDOWN_SECONDS, TimeUnit.SECONDS)
                throw failure
            }
        }

        private fun isPortRace(failure: Throwable): Boolean {
            val text = generateSequence(failure) { it.cause }.joinToString("\n") { it.message.orEmpty() }
            return "Address already in use" in text || "Bind to port" in text
        }

        private fun startSshd(
            sshd: Path,
            config: Path,
            log: Path,
        ): Process =
            ProcessBuilder(sshd.toString(), "-D", "-e", "-f", config.toString())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start()

        private fun marker(): String = "herdr-e2e-" + randomHex(8)

        private fun randomHex(bytes: Int): String {
            val buffer = ByteArray(bytes)
            java.security.SecureRandom().nextBytes(buffer)
            return buffer.joinToString("") { "%02x".format(it) }
        }

        private fun freePort(): Int = ServerSocket(0, 1, InetAddress.getByName(HOST)).use { it.localPort }

        private fun generateKey(
            keygen: Path,
            path: Path,
        ) {
            val command =
                listOf(keygen.toString(), "-q", "-t", "ed25519", "-N", "", "-C", KEY_COMMENT, "-f", path.toString())
            val result = runCommand(command)
            check(result.exitCode == 0) { "ssh-keygen failed: ${result.stderr}" }
        }

        /** Parses the generated host key and cross-checks the fingerprint against `ssh-keygen`. */
        private fun hostKeyIdentity(
            keygen: Path,
            hostKeyFile: Path,
        ): Pair<SshHostKey, String> {
            val publicFile = hostKeyFile.resolveSibling(hostKeyFile.fileName.toString() + ".pub")
            val fields = Files.readString(publicFile).trim().split(" ")
            val key = SshHostKey.fromBlob(Base64.getDecoder().decode(fields[1]))
            val listed = runCommand(listOf(keygen.toString(), "-l", "-E", "sha256", "-f", publicFile.toString()))
            check(listed.exitCode == 0) { "ssh-keygen -l failed: ${listed.stderr}" }
            val fingerprint = listed.stdout.trim().split(Regex("\\s+"))[1]
            check(fingerprint.startsWith("SHA256:")) { "ssh-keygen returned no SHA-256 fingerprint: ${listed.stdout}" }
            check(key.fingerprint == fingerprint) {
                "SDK host key fingerprint ${key.fingerprint} does not match ssh-keygen $fingerprint"
            }
            return key to fingerprint
        }

        private fun writeWrapper(
            root: Path,
            environment: Map<String, String>,
            core: Path,
            marker: String,
        ): Path {
            val exports =
                environment.entries
                    .joinToString("\n") { (key, value) -> "$key=${shellQuote(value)}" }
            val exportNames = environment.keys.joinToString(" ")
            val content =
                """
                #!/bin/sh
                if [ "${'$'}${SETENV_MARKER}" != "$marker" ]; then
                  echo "sshd SetEnv did not reach the session" >&2
                  exit 96
                fi
                echo "herdr-ssh-e2e diagnostic" >&2
                $exports
                export $exportNames
                exec ${shellQuote(core.toString())} connect
                """.trimIndent() + "\n"
            val path = root.resolve("wrapper.sh")
            Files.writeString(path, content)
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"))
            return path
        }

        private fun shellQuote(word: String): String {
            require('\'' !in word && '\n' !in word) { "test path is not shell-quotable: $word" }
            return "'$word'"
        }

        private fun sshdConfig(
            port: Int,
            root: Path,
            hostKeyFile: Path,
            marker: String,
        ): String =
            """
            Port $port
            ListenAddress $HOST
            HostKey $hostKeyFile
            PidFile ${root.resolve("sshd.pid")}
            AuthorizedKeysFile ${root.resolve("authorized_keys")}
            StrictModes no
            UsePAM no
            PasswordAuthentication no
            KbdInteractiveAuthentication no
            PermitEmptyPasswords no
            PubkeyAuthentication yes
            AuthenticationMethods publickey
            PermitUserEnvironment yes
            SetEnv $SETENV_MARKER=$marker
            HostKeyAlgorithms ssh-ed25519
            PubkeyAcceptedAlgorithms ssh-ed25519
            MaxAuthTries 2
            LoginGraceTime 30
            PrintMotd no
            LogLevel VERBOSE
            """.trimIndent() + "\n"

        private fun awaitListening(
            process: Process,
            port: Int,
            log: Path,
        ) {
            val deadline = System.nanoTime() + START_TIMEOUT_MILLIS * NANOS_PER_MILLI
            while (System.nanoTime() < deadline) {
                if (!process.isAlive) {
                    fail("sshd exited during startup: ${Files.readString(log)}")
                }
                val reachable =
                    try {
                        Socket().use {
                            it.connect(InetSocketAddress(InetAddress.getByName(HOST), port), PROBE_TIMEOUT_MILLIS)
                        }
                        true
                    } catch (_: IOException) {
                        false
                    }
                if (reachable) return
                Thread.sleep(POLL_MILLIS)
            }
            fail("sshd did not listen on $HOST:$port within $START_TIMEOUT_MILLIS ms: ${Files.readString(log)}")
        }
    }
}

/** The stdout, stderr, and exit status of one local command. */
internal data class CommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
)

/** Runs [command] to completion with a deadline and explicit environment. */
internal fun runCommand(
    command: List<String>,
    environment: Map<String, String>? = null,
    timeoutSeconds: Long = 15,
): CommandResult {
    val builder = ProcessBuilder(command)
    if (environment != null) {
        builder.environment().clear()
        builder.environment().putAll(environment)
    }
    val process = builder.start()
    try {
        check(process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            "${command.first()} did not finish within $timeoutSeconds s"
        }
        return CommandResult(
            process.exitValue(),
            process.inputStream.readAllBytes().decodeToString(),
            process.errorStream.readAllBytes().decodeToString(),
        )
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
}
