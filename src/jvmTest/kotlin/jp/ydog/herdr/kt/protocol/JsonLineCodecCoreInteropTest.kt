package jp.ydog.herdr.kt.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JsonLineCodecCoreInteropTest {
    @Test
    fun exchangesPlainHelloWithThePinnedCoreUsingTheSdkCodec() {
        val executable = System.getenv("HERDR_CORE_EXECUTABLE")
        assumeTrue("Run this test through scripts/build-03/lifecycle.py", executable != null)
        val pinnedExecutable = requireIsolatedCoreExecutable(System.getenv())
        val request = """{"jsonrpc":"2.0","id":71,"method":"hello","params":{}}"""
        val sdkRequest = JsonLineCodec().encode(request)
        assertContentEquals(
            (request + "\n").encodeToByteArray(),
            sdkRequest,
            "SDK request must have exactly one final LF",
        )
        val process = ProcessBuilder(pinnedExecutable, "connect").start()

        try {
            process.outputStream.use { it.write(sdkRequest) }
            assertTrue(process.waitFor(5, TimeUnit.SECONDS), "pinned Core connect exceeded 5 seconds")

            val output = process.inputStream.use { it.readBytes() }
            val error = process.errorStream.bufferedReader().use { it.readText() }
            assertEquals(0, process.exitValue(), error)

            val framedSuffix = byteArrayOf(0x00, 0xff.toByte(), 0x10, 0x0a)
            val readAhead = output + framedSuffix
            val codec = JsonLineCodec()
            val reply = codec.feed(readAhead)
            val response = assertNotNull(reply.message)
            assertEquals(output.size, reply.bytesConsumed)
            assertContentEquals(framedSuffix, readAhead.copyOfRange(reply.bytesConsumed, readAhead.size))
            assertNull(codec.endOfInput())

            assertCoreHelloResponse(response)
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
                process.waitFor(1, TimeUnit.SECONDS)
            }
            // The lifecycle runner owns this session: it starts the server and stops it after the
            // workload. Stopping it here would break the next test in the same class and the runner's
            // own pidfd exit check.
        }
    }

    @Test
    fun exchangesFramedTerminalListWithThePinnedCoreUsingTheBinaryCodec() {
        val executable = System.getenv("HERDR_CORE_EXECUTABLE")
        assumeTrue("Run this test through scripts/build-03/lifecycle.py", executable != null)
        val pinnedExecutable = requireIsolatedCoreExecutable(System.getenv())
        val process = ProcessBuilder(pinnedExecutable, "connect").start()
        val reader =
            java.util.concurrent.Executors
                .newSingleThreadExecutor()
        try {
            val input = process.inputStream
            val output = process.outputStream
            val helloRequest = """{"jsonrpc":"2.0","id":71,"method":"hello","params":{"framed":true}}"""
            output.write(JsonLineCodec().encode(helloRequest))
            output.flush()
            val hello = reader.submit<String> { input.readLineBytes() }.get(5, TimeUnit.SECONDS)
            assertCoreHelloResponse(hello, expectedFramed = true)

            val request = """{"jsonrpc":"2.0","id":72,"method":"terminal.list","params":{}}""".encodeToByteArray()
            output.write(BinaryFrameCodec().encode(BinaryFrame(0u, 0u, request)))
            output.flush()
            val responseBytes =
                reader
                    .submit<ByteArray> {
                        val header = input.readExact(9)
                        val announcedLength =
                            (header[5].toUByte().toUInt()) or
                                (header[6].toUByte().toUInt() shl 8) or
                                (header[7].toUByte().toUInt() shl 16) or
                                (header[8].toUByte().toUInt() shl 24)
                        check(announcedLength <= BinaryFrameLimits.CORE_MAX_PAYLOAD_BYTES.toUInt())
                        header + input.readExact(announcedLength.toInt())
                    }.get(5, TimeUnit.SECONDS)
            val reply = BinaryFrameCodec().feed(responseBytes).single()
            assertEquals(0u, reply.channel)
            assertEquals(0u.toUByte(), reply.kind)
            val envelope = Json.parseToJsonElement(reply.payload.decodeToString()).jsonObject
            assertTrue("error" !in envelope, "terminal.list reply must not contain an error")
            assertEquals(72, envelope.getValue("id").jsonPrimitive.int)
            assertTrue("terminals" in envelope.getValue("result").jsonObject)

            output.close()
            assertTrue(process.waitFor(5, TimeUnit.SECONDS), "pinned Core connect exceeded 5 seconds")
            assertEquals(0, process.exitValue(), process.errorStream.bufferedReader().use { it.readText() })
        } finally {
            reader.shutdownNow()
            if (process.isAlive) {
                process.destroyForcibly()
                process.waitFor(1, TimeUnit.SECONDS)
            }
            // The lifecycle runner owns this session: it starts the server and stops it after the
            // workload. Stopping it here would break the next test in the same class and the runner's
            // own pidfd exit check.
        }
    }
}

class JsonLineCodecCoreInteropResponseTest {
    @Test
    fun rejectsCoercionsInvalidLiteralsAndAnErrorAlongsideTheResult() {
        val valid = """{"jsonrpc":"2.0","id":71,"result":{"version":"0.1.23","generation":1,"framed":false}}"""
        val invalidResponses =
            listOf(
                valid.replace(""""id":71""", """"id":"71""""),
                valid.replace(""""id":71""", """"id":071"""),
                valid.replace(""""generation":1""", """"generation":01"""),
                valid.replace(""""framed":false""", """"framed":FALSE"""),
                valid.replace(""""result":""", """"error":{"code":-1,"message":"failed"},"result":"""),
            )
        for (response in invalidResponses) {
            assertFailsWith<AssertionError> { assertCoreHelloResponse(response) }
        }
    }
}

private fun assertCoreHelloResponse(
    response: String,
    expectedFramed: Boolean = false,
) {
    val envelope = Json.parseToJsonElement(response).jsonObject
    assertTrue("error" !in envelope, "successful response must not contain an error")
    val id = envelope.getValue("id").jsonPrimitive
    assertTrue(!id.isString, "response id must be a JSON number, not a string")
    assertEquals("71", id.content)
    assertEquals(71, id.int)
    val jsonrpc = envelope.getValue("jsonrpc").jsonPrimitive
    assertTrue(jsonrpc.isString, "jsonrpc must be a JSON string")
    assertEquals("2.0", jsonrpc.content)
    val result = envelope.getValue("result").jsonObject
    val version = result.getValue("version").jsonPrimitive
    assertTrue(version.isString, "version must be a JSON string")
    assertEquals("0.1.23", version.content)
    val generation = result.getValue("generation").jsonPrimitive
    assertTrue(!generation.isString, "generation must be a JSON number, not a string")
    assertEquals("1", generation.content)
    assertEquals(1, generation.int)
    val framed = result.getValue("framed").jsonPrimitive
    assertTrue(!framed.isString, "framed must be a JSON boolean, not a string")
    assertEquals(expectedFramed.toString(), framed.content)
    assertEquals(expectedFramed, framed.boolean)
}

private fun java.io.InputStream.readLineBytes(): String {
    val bytes = ByteArrayOutputStream()
    while (true) {
        val byte = read()
        if (byte < 0) throw java.io.EOFException("EOF before newline")
        if (byte == '\n'.code) return bytes.toByteArray().decodeToString()
        bytes.write(byte)
    }
}

private fun java.io.InputStream.readExact(size: Int): ByteArray {
    val bytes = ByteArray(size)
    var offset = 0
    while (offset < size) {
        val read = read(bytes, offset, size - offset)
        if (read < 0) throw java.io.EOFException("Expected $size bytes, received $offset")
        offset += read
    }
    return bytes
}

class JsonLineCodecCoreInteropEnvironmentTest {
    @Test
    fun rejectsAnExecutablePathWithoutLifecycleIsolation() {
        assertFailsWith<IllegalStateException> {
            requireIsolatedCoreExecutable(mapOf("HERDR_CORE_EXECUTABLE" to "/tmp/herdr-core"))
        }
    }

    @Test
    fun rejectsAnInheritedCoreSocketInTheTestEnvironment() {
        val root = Files.createTempDirectory("herdr-build-03-").toFile()
        try {
            root.resolve("home").mkdir()
            root.resolve("gradle-home").mkdir()
            val environment = isolatedEnvironment(root).toMutableMap()
            environment["HC_SOCKET"] = "/tmp/inherited.sock"
            val error = assertFailsWith<IllegalStateException> { requireIsolatedCoreExecutable(environment) }
            assertEquals("HC_SOCKET must not be inherited", error.message)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun isolatedEnvironment(root: File) =
        mapOf(
            "HERDR_CORE_EXECUTABLE" to root.resolve("herdr-core").path,
            "HOME" to root.resolve("home").path,
            "HC_SESSION" to "build03-${"a".repeat(32)}",
            "XDG_RUNTIME_DIR" to root.resolve("run").path,
            "XDG_STATE_HOME" to root.resolve("state").path,
            "XDG_CONFIG_HOME" to root.resolve("config").path,
            "XDG_CACHE_HOME" to root.resolve("cache").path,
            "XDG_DATA_HOME" to root.resolve("data").path,
            "GRADLE_USER_HOME" to root.resolve("gradle-home").path,
        )
}

internal fun requireIsolatedCoreExecutable(environment: Map<String, String>): String {
    val executable = checkNotNull(environment["HERDR_CORE_EXECUTABLE"])
    val home = File(checkNotNull(environment["HOME"]))
    val root = checkNotNull(home.parentFile)
    val session = checkNotNull(environment["HC_SESSION"])
    check(session.matches(Regex("build03-[0-9a-f]{32}")))
    check(home.name == "home" && root.name.startsWith("herdr-build-03-"))
    check(environment["HC_SOCKET"] == null) { "HC_SOCKET must not be inherited" }
    check(File(checkNotNull(environment["GRADLE_USER_HOME"])) == File(root, "gradle-home"))

    val binary = File(executable)
    check(binary.parentFile == root && binary.name == "herdr-core" && binary.isFile && binary.canExecute())
    for ((variable, directory) in mapOf(
        "XDG_RUNTIME_DIR" to "run",
        "XDG_STATE_HOME" to "state",
        "XDG_CONFIG_HOME" to "config",
        "XDG_CACHE_HOME" to "cache",
        "XDG_DATA_HOME" to "data",
    )) {
        check(File(checkNotNull(environment[variable])) == File(root, directory))
    }
    return executable
}
