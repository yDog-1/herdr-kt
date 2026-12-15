package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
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
    private var serverStopped = false

    /** The isolated tree, so a scripted program can wait on a file this fixture creates. */
    val scratch: Path get() = root

    internal val documentStore: Path get() = root.resolve("state/herdr-core").resolve(session).resolve("docs.json")

    /** Creates a file in [scratch], releasing a program scripted to wait for that name. */
    fun touch(name: String) {
        Files.write(root.resolve(name), ByteArray(0))
    }

    fun transportConfig(): LocalProcessConfig =
        LocalProcessConfig(
            executable = binary.toString(),
            arguments = listOf("connect"),
            environment = environment,
        )

    // Reset an inherited ignored SIGHUP so Core can hang up a terminal without escalating to TERM.
    private val connectCommand = listOf("env", "--default-signal=HUP", binary.toString(), "connect")

    /** Opens an SDK transport. The caller closes it; the fixture stops any Core it starts. */
    fun connectTransport(): LocalProcessTransport {
        serverStopped = false
        return LocalProcessTransport.start(
            LocalProcessConfig(
                executable = connectCommand.first(),
                arguments = connectCommand.drop(1),
                environment = environment,
                workingDirectory = root,
            ),
        )
    }

    fun connect(): Connection {
        serverStopped = false
        val stderr = root.resolve("connect-stderr-${connections.size}.log")
        val builder =
            ProcessBuilder(connectCommand)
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
        private var framed = false

        /** Sends one JSON line and returns the reply with the matching ID, stashing notices. */
        fun callJson(
            id: Int,
            method: String,
            params: String = "{}",
        ): JsonObject {
            writeLine("""{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}""")
            while (true) {
                val reply = readNewJsonLine()
                if (reply.intValue("id") == id) {
                    val framedReply = reply.objectValue("result")?.get("framed")
                    if (method == "hello" && framedReply?.jsonPrimitive?.boolean == true) framed = true
                    return reply
                }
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
            check(!framed) { "a plain JSON line after a framed hello is a malformed frame; use callFramed" }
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

        fun readFrame() = stashedFrames.removeFirstOrNull() ?: readNewFrame(deadlineIn(REPLY_TIMEOUT_SECONDS * 1000))

        /** Reads the next frame, or returns null when no frame starts within [millis]. */
        fun readFrameWithin(millis: Long) = stashedFrames.removeFirstOrNull() ?: readUnstashed(deadlineIn(millis))

        fun sendData(
            channel: Int,
            bytes: ByteArray,
        ) = writeFrame(channel, DATA, bytes)

        fun sendCredit(
            channel: Int,
            bytes: Int,
        ) = writeFrame(channel, CREDIT, littleEndian(4) { putInt(bytes) })

        fun sendResize(
            channel: Int,
            cols: Int,
            rows: Int,
        ) = writeFrame(
            channel,
            RESIZE,
            littleEndian(4) {
                putShort(cols.toShort())
                putShort(rows.toShort())
            },
        )

        fun sendFocus(
            channel: Int,
            focused: Boolean,
        ) = writeFrame(channel, FOCUS, byteArrayOf(if (focused) 1 else 0))

        fun sendFacts(
            channel: Int,
            facts: String,
        ) = writeFrame(channel, FACTS, facts.toByteArray())

        fun sendClose(channel: Int) = writeFrame(channel, CLOSE, ByteArray(0))

        private fun littleEndian(
            size: Int,
            fill: ByteBuffer.() -> Unit,
        ): ByteArray =
            ByteBuffer
                .allocate(size)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply(fill)
                .array()

        /**
         * Reads frames until one matches [accept], keeping the others stashed in arrival order.
         * Returns null when no frame starts before [millis]. A partial frame still raises.
         */
        fun readFrameWhere(
            millis: Long,
            accept: (Frame) -> Boolean,
        ): Frame? {
            val deadline = deadlineIn(millis)
            val queued = mutableListOf<Frame>()
            while (stashedFrames.isNotEmpty()) queued += stashedFrames.removeFirst()
            val kept = mutableListOf<Frame>()
            var taken: Frame? = null
            for (frame in queued) {
                if (taken == null && accept(frame)) taken = frame else kept += frame
            }
            while (taken == null) {
                val frame = readUnstashed(deadline) ?: break
                if (accept(frame)) taken = frame else kept += frame
            }
            kept.asReversed().forEach { stashedFrames.addFirst(it) }
            return taken
        }

        private fun deadlineIn(millis: Long): Long = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)

        private fun readUnstashed(deadline: Long): Frame? {
            while (input.available() == 0) {
                if (!process.isAlive) throw IllegalStateException("core closed its stream for session $session")
                if (System.nanoTime() > deadline) return null
                Thread.sleep(POLL_MILLIS)
            }
            return readNewFrame(deadline)
        }

        private fun readNewFrame(deadline: Long): Frame {
            val header = readExactly(FRAME_HEADER, deadline)
            val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val channel = buffer.int
            val kind = buffer.get().toInt() and 0xFF
            val payload = readExactly(buffer.int, deadline)
            return Frame(channel, kind, payload)
        }

        /**
         * Reads exactly [size] bytes. Reading one byte at a time keeps the next line or frame
         * intact on the same stream; the poll bounds the wait instead of blocking forever.
         */
        private fun readExactly(
            size: Int,
            deadline: Long,
        ): ByteArray {
            val bytes = ByteArray(size)
            var offset = 0
            while (offset < size) {
                awaitByte(deadline)
                val read = input.read(bytes, offset, minOf(input.available(), size - offset))
                if (read < 0) throw IllegalStateException("core closed its stream for session $session")
                offset += read
            }
            return bytes
        }

        private fun readLine(): String {
            val bytes = ByteArrayOutputStream()
            val deadline = deadlineIn(REPLY_TIMEOUT_SECONDS * 1000)
            while (true) {
                awaitByte(deadline)
                val next = input.read()
                if (next < 0) throw IllegalStateException("core closed its stream for session $session")
                if (next == '\n'.code) return bytes.toString(Charsets.UTF_8.name())
                if (next != '\r'.code) bytes.write(next)
            }
        }

        private fun awaitByte(deadline: Long) {
            while (input.available() == 0) {
                if (!process.isAlive) throw IllegalStateException("core closed its stream for session $session")
                if (System.nanoTime() > deadline) {
                    throw IllegalStateException("frame timed out from session $session; stderr=${stderrText()}")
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

    fun startServer(extraEnvironment: Map<String, String>) {
        val outputPath = root.resolve("server-start.log")
        val builder =
            ProcessBuilder(binary.toString(), "server", "start")
                .directory(root.toFile())
                .redirectErrorStream(true)
                .redirectOutput(outputPath.toFile())
        builder.environment().clear()
        builder.environment().putAll(environment)
        builder.environment().putAll(extraEnvironment)
        val process = builder.start()
        if (!process.waitFor(REPLY_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            val reaped = reapStop(process)
            error("server start did not exit for session $session; reaped=$reaped")
        }
        check(process.exitValue() == 0) { "server start failed for session $session: ${Files.readString(outputPath)}" }
        serverStopped = false
    }

    /**
     * Stops this session's daemon, once. A later call, including the one in [close], does nothing,
     * because a second `server stop` finds no running core and reports `stopped:false`.
     */
    fun stopServer() {
        if (serverStopped) return
        val outputPath = root.resolve("server-stop.log")
        val builder =
            ProcessBuilder(binary.toString(), "server", "stop")
                .directory(root.toFile())
                .redirectErrorStream(true)
                .redirectOutput(outputPath.toFile())
        builder.environment().clear()
        builder.environment().putAll(environment)
        val stop = builder.start()
        val exited =
            try {
                stop.waitFor(REPLY_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (interrupted: InterruptedException) {
                if (!reapStop(stop)) interrupted.addSuppressed(IllegalStateException("stop command did not exit"))
                throw interrupted
            }
        if (!exited) {
            val reaped = reapStop(stop)
            val output = Files.newInputStream(outputPath).use { it.readNBytes(STOP_OUTPUT_LIMIT).decodeToString() }
            error("server stop did not exit for session $session; reaped=$reaped; output=$output")
        }
        val output = Files.newInputStream(outputPath).use { it.readNBytes(STOP_OUTPUT_LIMIT).decodeToString() }
        check(stop.exitValue() == 0) { "server stop failed for session $session: $output" }
        check(output.contains("\"stopped\":true")) {
            "server stop did not report stopped: $output"
        }
        serverStopped = true
    }

    private fun reapStop(process: Process): Boolean {
        process.destroyForcibly()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        var interrupted = false
        try {
            while (process.isAlive) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) break
                try {
                    process.waitFor(remaining, TimeUnit.NANOSECONDS)
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
        return !process.isAlive
    }

    companion object {
        const val CONTROL_CHANNEL = 0
        const val DATA = 0
        const val CREDIT = 1
        const val CLOSE = 2
        const val RESIZE = 3
        const val FOCUS = 4
        const val FACTS = 5
        const val FRAME_HEADER = 9
        private const val STOP_OUTPUT_LIMIT = 4096
        private const val REPLY_TIMEOUT_SECONDS = 20L
        private const val POLL_MILLIS = 2L
        private val counter = AtomicInteger()

        fun start(
            extraEnvironment: Map<String, String> = emptyMap(),
            baseEnvironment: Map<String, String> = System.getenv(),
        ): PinnedCoreFixture {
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

            val environment = inheritedCoreEnvironment(baseEnvironment)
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

/**
 * The host environment minus every name Core reads.
 *
 * A developer's `HC_HEARTBEAT_MS`, `HC_FOREGROUND_MS`, `HC_SPAWN_MS`, or `HC_SESSION` must not
 * change a conformance run. Tests that need a timing pin pass it in `extraEnvironment`, which is
 * applied after this strip.
 */
internal fun inheritedCoreEnvironment(base: Map<String, String>): LinkedHashMap<String, String> {
    val environment = LinkedHashMap(base)
    environment.keys.removeAll { it.startsWith("HC_") }
    listOf("SSH_CONNECTION", "SSH_CLIENT", "SSH_TTY").forEach { environment.remove(it) }
    return environment
}
