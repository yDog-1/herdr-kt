package dev.herdr.sdk.session

import dev.herdr.sdk.protocol.requireIsolatedCoreExecutable
import dev.herdr.sdk.rpc.generated.DocGetRpc
import dev.herdr.sdk.rpc.generated.FileReadRpc
import dev.herdr.sdk.rpc.generated.FileWriteRpc
import dev.herdr.sdk.rpc.generated.OptionalNullable
import dev.herdr.sdk.rpc.generated.ServerStatusRpc
import dev.herdr.sdk.rpc.generated.TemplatesRpc
import dev.herdr.sdk.transport.ByteStreamTransport
import dev.herdr.sdk.transport.LocalProcessConfig
import dev.herdr.sdk.transport.LocalProcessTransport
import dev.herdr.sdk.transport.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HerdrSessionCoreInteropTest {
    @Test
    fun templatesListDecodesAgainstThePinnedCore() =
        runBlocking {
            val session = connectToPinnedCore(framed = false)
            try {
                val typed = TemplatesRpc.list(session)
                val raw = session.call("templates.list").jsonObject.getValue("templates") as JsonArray
                assertEquals(raw.size, typed.templates.size)
                typed.templates.zip(raw).forEach { (template, json) ->
                    val fields = json.jsonObject
                    assertEquals(fields.getValue("name").jsonPrimitive.content, template.name)
                    assertEquals(fields.getValue("description").jsonPrimitive.content, template.description)
                    assertEquals(fields.getValue("command").jsonPrimitive.content, template.command)
                }
            } finally {
                session.close()
            }
        }

    @Test
    fun serverStatusDecodesAgainstThePinnedCore() =
        runBlocking {
            val session = connectToPinnedCore(framed = false)
            try {
                val status = ServerStatusRpc.status(session)
                assertEquals("0.1.23", status.version)
                assertTrue(status.pid > 0u)
                assertTrue(status.uptimeMs > 0uL)
                assertTrue(status.core.id.isNotBlank())
                assertTrue(status.core.name.isNotBlank())
                val raw = session.call("server.status").jsonObject
                assertEquals(
                    raw
                        .getValue("pid")
                        .jsonPrimitive.content
                        .toUInt(),
                    status.pid,
                )
                assertTrue(
                    status.uptimeMs <=
                        raw
                            .getValue("uptime_ms")
                            .jsonPrimitive.content
                            .toULong(),
                )
                assertEquals((raw.getValue("holders") as JsonArray).size, status.holders.size)
            } finally {
                session.close()
            }
        }

    @Test
    fun fileWriteAndReadBindingsDecodeAgainstThePinnedCore() =
        runBlocking {
            val core = pinnedCoreConfig()
            val home = Path.of(core.environment.getValue("HOME"))
            val directory = Files.createTempDirectory(home, "rpc-03-")
            val path = directory.resolve("notes.txt")
            val session = connectToPinnedCore(framed = false)
            try {
                val content = "alpha\nbeta\n"
                val written =
                    FileWriteRpc.write(
                        session,
                        path = path.toString(),
                        data = Base64.getEncoder().encodeToString(content.encodeToByteArray()),
                    )
                assertEquals(path.toString(), written.path)
                assertEquals(content.encodeToByteArray().size.toULong(), written.bytes)

                val typedRead = FileReadRpc.read(session, path = path.toString(), limit = OptionalNullable.Value(1uL))
                val rawRead =
                    session
                        .call(
                            "file.read",
                            buildJsonObject {
                                put("path", path.toString())
                                put("limit", 1)
                            },
                        ).jsonObject
                assertEquals(rawRead.getValue("text").jsonPrimitive.content, typedRead.text)
                assertEquals(rawUnsigned(rawRead, "first"), typedRead.first)
                assertEquals(rawUnsigned(rawRead, "last"), typedRead.last)
                assertEquals(rawUnsigned(rawRead, "lines"), typedRead.lines)
                assertTrue(typedRead.text.contains("alpha"))
            } finally {
                session.close()
                Files.deleteIfExists(path)
                Files.deleteIfExists(directory)
            }
        }

    @Test
    fun docGetBindingDecodesAgainstThePinnedCore() =
        runBlocking {
            val session = connectToPinnedCore(framed = false)
            try {
                val setVersion =
                    session
                        .call(
                            "doc.set",
                            buildJsonObject {
                                put("name", "rpc03")
                                put("value", buildJsonObject { put("kept", true) })
                                put("version", 0)
                            },
                        ).jsonObject
                        .getValue("version")
                        .jsonPrimitive
                        .content
                        .toULong()
                val doc = DocGetRpc.get(session, name = "rpc03")
                assertEquals(setVersion, doc.version)
                assertEquals("""{"kept":true}""", doc.value.toString())
            } finally {
                session.close()
            }
        }

    @Test
    fun discoversThePinnedCoreOverPlainMode() =
        runBlocking {
            val session = connectToPinnedCore(framed = false)
            try {
                assertEquals(
                    "false",
                    session.hello
                        .getValue("framed")
                        .jsonPrimitive.content,
                )
                val discovered = session.call("rpc.discover")
                val pinnedSchema = Json.parseToJsonElement(Files.readString(Path.of("schema/hc.openrpc.json")))
                assertEquals(pinnedSchema, discovered, "rpc.discover differs from the pinned OpenRPC schema")
                assertAdvertisedHelloMatchesDiscovery(session.hello, discovered, pinnedSchema)
            } finally {
                session.close()
            }
        }

    @Test
    fun pinnedCoreMayApplyFileWriteBeforeItsReplyIsDropped() =
        runBlocking {
            val core = pinnedCoreConfig()
            val home = Path.of(core.environment.getValue("HOME"))
            val directory = Files.createTempDirectory(home, "session-03-")
            val path = directory.resolve("written.txt")
            val content = "write completed before the reply was dropped"
            try {
                val droppingTransport = DropRpcResponseTransport(LocalProcessTransport.start(core), "file.write")
                val session = HerdrSession.connect(droppingTransport)
                try {
                    val failure =
                        assertFailsWith<RpcOutcomeUnknownException> {
                            session.call(
                                "file.write",
                                buildJsonObject {
                                    put("path", path.toString())
                                    put("data", Base64.getEncoder().encodeToString(content.encodeToByteArray()))
                                },
                                timeoutMillis = 250,
                            )
                        }
                    assertEquals("file.write", failure.method)
                    withTimeout(5_000) { droppingTransport.awaitDroppedResponse() }
                    assertEquals(content, Files.readString(path))
                    session.call("server.status")
                    assertEquals(listOf("hello", "file.write", "server.status"), droppingTransport.sentMethods)
                } finally {
                    session.close()
                }
            } finally {
                Files.deleteIfExists(path)
                Files.deleteIfExists(directory)
            }
        }

    @Test
    fun negotiatesAndCallsThePinnedCoreOverFramedMode() =
        runBlocking {
            val session = connectToPinnedCore(framed = true)
            try {
                val result = session.call("terminal.list").jsonObject
                assertTrue(result["terminals"] is kotlinx.serialization.json.JsonArray)
                assertTrue(result["machines"] is kotlinx.serialization.json.JsonArray)
                val discovered = session.call("rpc.discover")
                val pinnedSchema = Json.parseToJsonElement(Files.readString(Path.of("schema/hc.openrpc.json")))
                assertEquals(pinnedSchema, discovered, "rpc.discover differs from the pinned OpenRPC schema")
                assertAdvertisedHelloMatchesDiscovery(session.hello, discovered, pinnedSchema)
                assertEquals(
                    "0.1.23",
                    session.hello
                        .getValue("version")
                        .jsonPrimitive.content,
                )
            } finally {
                session.close()
            }
        }
}

class HerdrSessionReplyDropFixtureTest {
    @Test
    fun dropsReplyExposedBeforeFinalShortWriteReturns(): Unit =
        runBlocking {
            val passedThrough = plainResult(3, """{"ok":true}""")
            val peer = ScriptedTransport { _, _ -> plainResult(2, """{"ok":true}""") + passedThrough }
            val readFinished = CompletableDeferred<Unit>()
            val delegate =
                object : ByteStreamTransport by peer {
                    override suspend fun write(
                        source: ByteArray,
                        offset: Int,
                        length: Int,
                    ): Int {
                        val count = peer.write(source, offset, minOf(length, 8))
                        if (source[offset + count - 1] == '\n'.code.toByte()) readFinished.await()
                        return count
                    }
                }
            val dropping = DropRpcResponseTransport(delegate, "file.write")
            val writing =
                async {
                    dropping.writeFully(jsonLine("""{"jsonrpc":"2.0","id":2,"method":"file.write"}"""))
                }
            try {
                val bytes = ByteArray(256)
                val read = withTimeout(1_000) { dropping.read(bytes) }
                assertEquals(passedThrough.decodeToString(), bytes.decodeToString(endIndex = read))
                withTimeout(1_000) { dropping.awaitDroppedResponse() }
            } finally {
                readFinished.complete(Unit)
                withTimeout(1_000) { writing.await() }
                dropping.close()
            }
        }
}

private suspend fun connectToPinnedCore(framed: Boolean) =
    HerdrSession.connect(
        LocalProcessTransport.start(pinnedCoreConfig()),
        framed,
    )

private fun pinnedCoreConfig(): LocalProcessConfig {
    val systemEnvironment = System.getenv()
    assumeTrue("Run this test through scripts/build-03/lifecycle.py", "HERDR_CORE_EXECUTABLE" in systemEnvironment)
    val executable = requireIsolatedCoreExecutable(systemEnvironment)
    val environment =
        systemEnvironment.filterKeys { key ->
            key in
                setOf(
                    "HOME",
                    "HC_SESSION",
                    "XDG_RUNTIME_DIR",
                    "XDG_STATE_HOME",
                    "XDG_CONFIG_HOME",
                    "XDG_CACHE_HOME",
                    "XDG_DATA_HOME",
                )
        }
    return LocalProcessConfig(executable = executable, arguments = listOf("connect"), environment = environment)
}

private class DropRpcResponseTransport(
    private val delegate: ByteStreamTransport,
    private val targetMethod: String,
) : ByteStreamTransport {
    private val droppedResponse = CompletableDeferred<Unit>()
    private var outgoing = ByteArray(0)
    private var incoming = ByteArray(0)
    private var readable = ByteArray(0)
    private var readOffset = 0

    @Volatile
    private var targetId: Long? = null
    val sentMethods = mutableListOf<String>()

    suspend fun awaitDroppedResponse() {
        droppedResponse.await()
    }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val offered = source.copyOfRange(offset, offset + length)
        val newline = offered.indexOf('\n'.code.toByte())
        val count = if (newline < 0) length else newline + 1
        val method =
            if (newline < 0) {
                null
            } else {
                val line = (outgoing + offered.copyOfRange(0, newline)).decodeToString()
                val request = Json.parseToJsonElement(line).jsonObject
                request.getValue("method").jsonPrimitive.content.also {
                    if (it == targetMethod) targetId = request.getValue("id").jsonPrimitive.long
                }
            }
        val written = delegate.write(source, offset, count)
        if (method != null && written == count) {
            sentMethods += method
            outgoing = ByteArray(0)
        } else if (written > 0) {
            outgoing += offered.copyOfRange(0, written)
        }
        return written
    }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int =
        if (length == 0) {
            0
        } else {
            val available = readAvailable()
            if (available <= 0) {
                available
            } else {
                val count = minOf(length, available)
                readable.copyInto(destination, offset, readOffset, readOffset + count)
                readOffset += count
                count
            }
        }

    private suspend fun readAvailable(): Int {
        while (readOffset == readable.size) {
            readable = ByteArray(0)
            readOffset = 0
            val buffer = ByteArray(8192)
            val count = delegate.read(buffer)
            if (count <= 0) return count
            incoming += buffer.copyOfRange(0, count)
            while (true) {
                val newline = incoming.indexOf('\n'.code.toByte())
                if (newline < 0) break
                val line = incoming.copyOfRange(0, newline + 1)
                incoming = incoming.copyOfRange(newline + 1, incoming.size)
                val response = Json.parseToJsonElement(line.decodeToString()).jsonObject
                val responseId = response["id"]?.jsonPrimitive?.content?.toLongOrNull()
                if (responseId != null && responseId == targetId && "method" !in response) {
                    droppedResponse.complete(Unit)
                } else {
                    readable += line
                }
            }
        }
        return readable.size - readOffset
    }

    override fun close() {
        delegate.close()
    }
}

private fun rawUnsigned(
    raw: JsonObject,
    field: String,
): ULong =
    raw
        .getValue(field)
        .jsonPrimitive
        .content
        .toULong()

private fun assertAdvertisedHelloMatchesDiscovery(
    hello: JsonObject,
    discovered: JsonElement,
    pinnedSchema: JsonElement,
) {
    val features = (hello.getValue("features") as JsonArray).map { it.jsonPrimitive.content }
    assertTrue("framed" in features)
    assertTrue("automatic_input" in features)
    assertTrue("resize_notifications" in features)

    val schemaMethods = pinnedSchema.jsonObject.getValue("methods") as JsonArray
    val schemaNames =
        schemaMethods.map {
            it.jsonObject
                .getValue("name")
                .jsonPrimitive.content
        }
    val discoveredNames =
        (discovered.jsonObject.getValue("methods") as JsonArray).map {
            it.jsonObject
                .getValue("name")
                .jsonPrimitive.content
        }
    val helloNames = (hello.getValue("methods") as JsonArray).map { it.jsonPrimitive.content }
    assertEquals(schemaNames, discoveredNames, "rpc.discover method order differs from the pinned schema")
    assertEquals(schemaNames, helloNames, "hello.methods differs from the pinned schema")
}
