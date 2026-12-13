package dev.herdr.sdk.conformance

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Starts the pinned official Core in an isolated session and speaks JSON lines to it.
 *
 * The fixture owns one `HC_SESSION` and one temporary XDG tree. [close] stops that session's daemon
 * and removes the tree. It never touches a live Core or a real SSH key.
 */
class PinnedCoreFixture private constructor(
    private val root: Path,
    private val binary: Path,
    private val session: String,
    private val environment: Map<String, String>,
) : AutoCloseable {
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null

    fun connect() {
        check(process == null) { "connect() called twice" }
        val builder =
            ProcessBuilder(binary.toString(), "connect")
                .directory(root.toFile())
                .redirectError(root.resolve("connect-stderr.log").toFile())
        builder.environment().clear()
        builder.environment().putAll(environment)
        val started = builder.start()
        process = started
        writer = started.outputStream.bufferedWriter()
        reader = started.inputStream.bufferedReader()
    }

    /** Sends one JSON line and returns the one reply line, parsed. */
    fun callRaw(line: String): JsonObject {
        val out = writer ?: error("call connect() first")
        val input = reader ?: error("call connect() first")
        try {
            out.write(line)
            out.newLine()
            out.flush()
        } catch (failure: IOException) {
            throw IllegalStateException(
                "cannot write to session $session; stderr=${stderrText()}",
                failure,
            )
        }
        return readReply(input)
    }

    fun callJson(
        id: Int,
        method: String,
        params: String,
    ): JsonObject = callRaw("""{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}""")

    override fun close() {
        runCatching { writer?.close() }
        runCatching { process?.waitFor(REPLY_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        runCatching { stopServer() }
        runCatching { root.toFile().deleteRecursively() }
    }

    private fun readReply(input: BufferedReader): JsonObject {
        val future = CompletableFuture.supplyAsync { input.readLine() }
        val line =
            try {
                future.get(REPLY_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (timeout: TimeoutException) {
                future.cancel(true)
                throw IllegalStateException(
                    "no reply within $REPLY_TIMEOUT_SECONDS s from session $session",
                    timeout,
                )
            } ?: error("core closed stdout for session $session")
        return Json.parseToJsonElement(line).jsonObject
    }

    private fun stderrText(): String {
        val path = root.resolve("connect-stderr.log")
        return runCatching { Files.readString(path) }.getOrDefault("")
    }

    private fun stopServer() {
        val builder =
            ProcessBuilder(binary.toString(), "server", "stop")
                .directory(root.toFile())
                .redirectErrorStream(true)
        builder.environment().clear()
        builder.environment().putAll(environment)
        val stop = builder.start()
        val output = stop.inputStream.bufferedReader().use { it.readText() }
        check(stop.waitFor(REPLY_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            "server stop did not exit for session $session"
        }
        check(stop.exitValue() == 0) { "server stop failed for session $session: $output" }
        check(output.contains("\"stopped\":true")) {
            "server stop did not report stopped: $output"
        }
    }

    companion object {
        private const val REPLY_TIMEOUT_SECONDS = 20L
        private val counter = AtomicInteger()

        fun start(): PinnedCoreFixture {
            val configured =
                System.getenv("HERDR_CORE_BIN")?.takeIf { it.isNotBlank() }
                    ?: error("HERDR_CORE_BIN must name the pinned herdr-core binary")
            val binary = Path.of(configured).toAbsolutePath()
            check(Files.isExecutable(binary)) { "$binary is not executable" }

            val root = Files.createTempDirectory("hcf")
            val home = Files.createDirectories(root.resolve("home"))
            val runtime = Files.createDirectories(root.resolve("run"))
            runCatching {
                Files.setPosixFilePermissions(runtime, PosixFilePermissions.fromString("rwx------"))
            }
            val state = Files.createDirectories(root.resolve("state"))
            val config = Files.createDirectories(root.resolve("config"))
            val session = "t${ProcessHandle.current().pid()}-${counter.getAndIncrement()}"

            val environment = LinkedHashMap(System.getenv())
            listOf("HC_TERMINAL_ID", "HC_SOCKET", "SSH_CONNECTION", "SSH_CLIENT", "SSH_TTY")
                .forEach { environment.remove(it) }
            environment["HC_SESSION"] = session
            environment["HOME"] = home.toString()
            environment["XDG_RUNTIME_DIR"] = runtime.toString()
            environment["XDG_STATE_HOME"] = state.toString()
            environment["XDG_CONFIG_HOME"] = config.toString()
            return PinnedCoreFixture(root, binary, session, environment)
        }
    }
}
