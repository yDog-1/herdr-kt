package dev.herdr.sdk.conformance

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Starts the pinned official Core in an isolated session and speaks its wire protocol.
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
    private val connections = mutableListOf<Connection>()

    fun connect(): Connection {
        val stderr = root.resolve("connect-stderr-${connections.size}.log")
        val builder =
            ProcessBuilder(binary.toString(), "connect")
                .directory(root.toFile())
                .redirectError(stderr.toFile())
        builder.environment().clear()
        builder.environment().putAll(environment)
        return Connection(builder.start(), stderr).also { connections += it }
    }

    /** One `connect` process: newline JSON in plain mode, framed bytes after a framed hello. */
    inner class Connection internal constructor(
        private val process: Process,
        private val stderrPath: Path,
    ) : AutoCloseable {
        private val input: InputStream = process.inputStream
        private val output: OutputStream = process.outputStream
        private val stashedLines = ArrayDeque<JsonObject>()
        private val stashedFrames = ArrayDeque<Frame>()

        /** Sends one JSON line and returns the reply with the matching ID, stashing notices. */
        fun callJson(
            id: Int,
            method: String,
            params: String = "{}",
        ): JsonObject {
            writeLine("""{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}""")
            while (true) {
                val reply = readNewJsonLine()
                if (reply.intValue("id") == id) return reply
                stashedLines.addLast(reply)
            }
        }

        /** Sends one raw line and returns its JSON-RPC response, stashing notifications. */
        fun callRaw(line: String): JsonObject {
            writeLine(line)
            while (true) {
                val reply = readNewJsonLine()
                if ("result" in reply || "error" in reply) return reply
                stashedLines.addLast(reply)
            }
        }

        fun writeLine(line: String) {
            try {
                synchronized(output) {
                    output.write((line + "\n").toByteArray())
                    output.flush()
                }
            } catch (failure: IOException) {
                throw IllegalStateException("cannot write to session $session; stderr=${stderrText()}", failure)
            }
        }

        fun readJsonLine(): JsonObject {
            val stashed = stashedLines.removeFirstOrNull()
            return stashed ?: readNewJsonLine()
        }

        private fun readNewJsonLine(): JsonObject = Json.parseToJsonElement(readLine()).jsonObject

        fun writeFrame(
            channel: Int,
            kind: Int,
            payload: ByteArray,
        ) {
            val header =
                ByteBuffer
                    .allocate(FRAME_HEADER)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(channel)
                    .put(kind.toByte())
                    .putInt(payload.size)
                    .array()
            synchronized(output) {
                output.write(header)
                output.write(payload)
                output.flush()
            }
        }

        /** Sends a channel-0 DATA request and returns the reply with the matching ID. */
        fun callFramed(
            id: Int,
            method: String,
            params: String = "{}",
        ): JsonObject {
            writeFrame(
                CONTROL_CHANNEL,
                DATA,
                """{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}""".toByteArray(),
            )
            val skipped = mutableListOf<Frame>()
            try {
                while (true) {
                    val frame = readFrame()
                    if (frame.channel == CONTROL_CHANNEL && frame.kind == DATA) {
                        val reply = Json.parseToJsonElement(frame.payload.decodeToString()).jsonObject
                        if (reply.intValue("id") == id) return reply
                    }
                    skipped += frame
                }
            } finally {
                skipped.asReversed().forEach { stashedFrames.addFirst(it) }
            }
        }

        fun readFrame(): Frame = stashedFrames.removeFirstOrNull() ?: readNewFrame()

        private fun readNewFrame(): Frame {
            val header = readExactly(FRAME_HEADER)
            val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val channel = buffer.int
            val kind = buffer.get().toInt() and 0xFF
            val payload = readExactly(buffer.int)
            return Frame(channel, kind, payload)
        }

        /**
         * Reads exactly [size] bytes. Reading one byte at a time keeps the next line or frame
         * intact on the same stream; the poll bounds the wait instead of blocking forever.
         */
        private fun readExactly(size: Int): ByteArray {
            val bytes = ByteArray(size)
            var offset = 0
            while (offset < size) {
                awaitByte()
                val read = input.read(bytes, offset, minOf(input.available(), size - offset))
                if (read < 0) throw IllegalStateException("core closed its stream for session $session")
                offset += read
            }
            return bytes
        }

        private fun readLine(): String {
            val bytes = ByteArrayOutputStream()
            while (true) {
                awaitByte()
                val next = input.read()
                if (next < 0) throw IllegalStateException("core closed its stream for session $session")
                if (next == '\n'.code) return bytes.toString(Charsets.UTF_8.name())
                if (next != '\r'.code) bytes.write(next)
            }
        }

        private fun awaitByte() {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(REPLY_TIMEOUT_SECONDS)
            while (input.available() == 0) {
                if (!process.isAlive) throw IllegalStateException("core closed its stream for session $session")
                if (System.nanoTime() > deadline) {
                    throw IllegalStateException(
                        "no data within $REPLY_TIMEOUT_SECONDS s from session $session; stderr=${stderrText()}",
                    )
                }
                Thread.sleep(POLL_MILLIS)
            }
        }

        private fun stderrText(): String = runCatching { Files.readString(stderrPath) }.getOrDefault("")

        fun closeInput() {
            runCatching { output.close() }
        }

        fun exitCode(): Int {
            check(process.waitFor(REPLY_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                "connect did not exit for session $session"
            }
            return process.exitValue()
        }

        override fun close() {
            closeInput()
            runCatching { process.waitFor(REPLY_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        }
    }

    class Frame(
        val channel: Int,
        val kind: Int,
        val payload: ByteArray,
    )

    override fun close() {
        connections.forEach { it.close() }
        try {
            stopServer()
        } finally {
            root.toFile().deleteRecursively()
        }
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
        const val CONTROL_CHANNEL = 0
        const val DATA = 0
        const val FRAME_HEADER = 9
        private const val REPLY_TIMEOUT_SECONDS = 20L
        private const val POLL_MILLIS = 2L
        private val counter = AtomicInteger()

        fun start(extraEnvironment: Map<String, String> = emptyMap()): PinnedCoreFixture {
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
            val session = "test-${ProcessHandle.current().pid()}-${counter.getAndIncrement()}"

            val environment = LinkedHashMap(System.getenv())
            listOf("HC_TERMINAL_ID", "HC_SOCKET", "SSH_CONNECTION", "SSH_CLIENT", "SSH_TTY")
                .forEach { environment.remove(it) }
            environment["HC_SESSION"] = session
            environment["HOME"] = home.toString()
            environment["XDG_RUNTIME_DIR"] = runtime.toString()
            environment["XDG_STATE_HOME"] = state.toString()
            environment["XDG_CONFIG_HOME"] = config.toString()
            environment.putAll(extraEnvironment)
            return PinnedCoreFixture(root, binary, session, environment)
        }
    }
}
