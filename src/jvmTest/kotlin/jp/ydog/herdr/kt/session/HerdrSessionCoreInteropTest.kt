package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.requireIsolatedCoreExecutable
import jp.ydog.herdr.kt.rpc.generated.Display
import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.Edit
import jp.ydog.herdr.kt.rpc.generated.FileEditRpc
import jp.ydog.herdr.kt.rpc.generated.FileReadRpc
import jp.ydog.herdr.kt.rpc.generated.FileWriteRpc
import jp.ydog.herdr.kt.rpc.generated.InitialSize
import jp.ydog.herdr.kt.rpc.generated.MachineExecRpc
import jp.ydog.herdr.kt.rpc.generated.MachineListRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.RpcDiscoverRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TemplatesRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalInterruptRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeepRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeysRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import jp.ydog.herdr.kt.transport.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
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
import kotlin.test.assertIs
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
                assertEquals(pinnedSchema, RpcDiscoverRpc.discover(session), "typed rpc.discover differs")
                assertAdvertisedHelloMatchesDiscovery(session.hello, discovered, pinnedSchema)
            } finally {
                session.close()
            }
        }

    @Test
    fun docSetAndFileEditBindingsDecodeAgainstThePinnedCore() =
        runBlocking {
            val core = pinnedCoreConfig()
            val home = Path.of(core.environment.getValue("HOME"))
            val directory = Files.createTempDirectory(home, "rpc03-set-")
            val path = directory.resolve("edited.txt")
            val session = connectToPinnedCore(framed = false)
            try {
                val content = "alpha beta\n"
                val written =
                    FileWriteRpc.write(
                        session,
                        path = path.toString(),
                        data =
                            java.util.Base64
                                .getEncoder()
                                .encodeToString(content.encodeToByteArray()),
                    )
                assertEquals(content.encodeToByteArray().size.toULong(), written.bytes)

                val edited =
                    FileEditRpc.edit(
                        session,
                        path = path.toString(),
                        edits = listOf(Edit(old = "beta", new = "gamma")),
                    )
                assertEquals(path.toString(), edited.path)
                assertEquals(
                    Files
                        .readString(path)
                        .encodeToByteArray()
                        .size
                        .toULong(),
                    edited.bytes,
                )
                assertTrue(FileReadRpc.read(session, path = path.toString()).text.contains("alpha gamma"))

                val name = "rpc03typed"
                val value = buildJsonObject { put("kept", true) }
                val set = DocSetRpc.set(session, name = name, value = value, version = 0uL)
                val got = DocGetRpc.get(session, name = name)
                assertEquals(set.version, got.version)
                assertEquals(value, got.value)
            } finally {
                session.close()
                Files.deleteIfExists(path)
                Files.deleteIfExists(directory)
            }
        }

    @Test
    fun machineListAndExecBindingsDecodeAgainstThePinnedCore() =
        runBlocking {
            val session = connectToPinnedCore(framed = false)
            try {
                val machines = MachineListRpc.list(session)
                val rawMachines =
                    session
                        .call("machine.list")
                        .jsonObject
                        .getValue("machines") as JsonArray
                assertEquals(rawMachines.size, machines.machines.size)

                val exec =
                    MachineExecRpc.exec(
                        session,
                        argv = Optional.Value(listOf("/bin/sh", "-c", "printf hi")),
                        env = Optional.Value(mapOf("SUITE" to "rpc03")),
                        timeout = OptionalNullable.Value(5.0),
                    )
                assertEquals(OptionalNullable.Value(0), exec.code)
                assertEquals(
                    "hi",
                    String(
                        java.util.Base64
                            .getDecoder()
                            .decode(exec.stdout),
                    ),
                )
                assertEquals("", exec.stderr)
                assertTrue(exec.ms > 0uL)
                assertTrue(!exec.timedOut && !exec.truncated)

                val failed =
                    MachineExecRpc.exec(
                        session,
                        argv = Optional.Value(listOf("/bin/sh", "-c", "exit 3")),
                    )
                assertEquals(OptionalNullable.Value(3), failed.code)
            } finally {
                session.close()
            }
        }

    @Test
    fun terminalLifecycleBindingsDecodeAgainstThePinnedCore() =
        runBlocking {
            val session = connectToPinnedCore(framed = false)
            val argv = listOf("/bin/sh", "-c", "read -r line; printf '<%s>' \"\$line\"")
            var address: String? = null
            try {
                val run =
                    TerminalRunRpc.run(
                        session,
                        argv = Optional.Value(argv),
                        name = OptionalNullable.Value("typed"),
                        labels = Optional.Value(mapOf("suite" to "rpc03")),
                        size = OptionalNullable.Value(InitialSize(cols = 80u.toUShort(), rows = 24u.toUShort())),
                        display = OptionalNullable.Value(Display(fg = OptionalNullable.Value("#ffffff"))),
                    )
                address = run.address
                assertTrue(run.address.startsWith("t"), "unexpected address ${run.address}")
                assertEquals(80u.toUShort(), run.cols)
                assertEquals(24u.toUShort(), run.rows)
                assertEquals(OptionalNullable.Value("typed"), run.name)
                assertEquals(mapOf("suite" to "rpc03"), run.labels)

                val got = TerminalGetRpc.get(session, terminal = address)
                assertEquals("live", got.state)

                TerminalKeysRpc.keys(session, terminal = address, keys = listOf("h", "i", "enter"))

                val waited =
                    TerminalWaitRpc.wait(
                        session,
                        terminal = OptionalNullable.Value(address),
                        output = OptionalNullable.Value("hi"),
                        timeout = OptionalNullable.Value(5.0),
                    )
                assertTrue(waited.ended, "terminal.wait did not see the program end")
                assertEquals(OptionalNullable.Value(0), waited.exitCode)

                val read = TerminalReadRpc.read(session, terminal = address, lines = Optional.Value(2uL))
                assertTrue(read.text.contains("<hi>"), "terminal.read text was ${read.text}")

                val labelled =
                    TerminalLabelRpc.label(
                        session,
                        terminal = address,
                        labels = mapOf("suite" to "rpc03", "checked" to "yes"),
                    )
                assertEquals("yes", labelled.labels.getValue("checked"))

                val listed =
                    TerminalListRpc.list(
                        session,
                        all = Optional.Value(true),
                        labels = Optional.Value(mapOf("checked" to "yes")),
                    )
                assertTrue(listed.terminals.any { it.address == address })

                val removed = TerminalRmRpc.rm(session, terminal = address)
                assertEquals(address, removed.removed)
                address = null
            } finally {
                address?.let { leftover -> runCatching { TerminalRmRpc.rm(session, terminal = leftover) } }
                session.close()
            }
        }

    @Test
    fun terminalSendKeepInterruptPutKillBindingsDecodeAgainstThePinnedCore() =
        runBlocking {
            val session = connectToPinnedCore(framed = false)
            val addresses = mutableListOf<String>()
            try {
                val live = TerminalRunRpc.run(session, argv = Optional.Value(listOf("/bin/sh", "-c", "sleep 5")))
                addresses += live.address
                val sent = TerminalSendRpc.send(session, terminal = live.address, text = "echo hi")
                assertEquals(0uL, sent.turn)
                assertEquals(OptionalNullable.Null, sent.started)

                val kept = TerminalKeepRpc.keep(session, terminal = live.address, keep = true)
                assertEquals(Optional.Value(true), kept.keep)

                val put =
                    TerminalPutRpc.put(
                        session,
                        terminal = live.address,
                        name = "hi.txt",
                        data =
                            java.util.Base64
                                .getEncoder()
                                .encodeToString("hi".encodeToByteArray()),
                    )
                assertEquals(2uL, put.bytes)
                assertTrue(put.path.endsWith("hi.txt"), "unexpected put path ${put.path}")

                val interrupted =
                    TerminalInterruptRpc.interrupt(
                        session,
                        terminal = live.address,
                        timeout = OptionalNullable.Value(2.0),
                    )
                assertTrue(interrupted.outcome.isNotBlank())
                assertTrue(interrupted.key.isNotBlank())

                val doomed = TerminalRunRpc.run(session, argv = Optional.Value(listOf("/bin/sh", "-c", "sleep 5")))
                addresses += doomed.address
                val killed = TerminalKillRpc.kill(session, terminal = doomed.address)
                assertEquals("finished", killed.state)
                assertEquals(OptionalNullable.Value("killed"), killed.reason)
                assertEquals(doomed.address, TerminalRmRpc.rm(session, terminal = doomed.address).removed)
                addresses.remove(doomed.address)
                Unit
            } finally {
                for (leftover in addresses) {
                    runCatching { TerminalRmRpc.rm(session, terminal = leftover) }
                }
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
                    val deadline = ManualRpcDeadline()
                    val write =
                        async(deadline, start = CoroutineStart.UNDISPATCHED) {
                            runCatching {
                                session.call(
                                    "file.write",
                                    buildJsonObject {
                                        put("path", path.toString())
                                        put("data", Base64.getEncoder().encodeToString(content.encodeToByteArray()))
                                    },
                                )
                            }
                        }
                    withTimeout(5_000) {
                        droppingTransport.awaitDroppedResponse()
                        val statusBeforeExpiry = ServerStatusRpc.status(session)
                        assertTrue(statusBeforeExpiry.pid > 0u)
                        assertEquals(content, Files.readString(path))

                        deadline.expire()
                        val failure = assertIs<RpcOutcomeUnknownException>(write.await().exceptionOrNull())
                        assertEquals("file.write", failure.method)
                        assertEquals(statusBeforeExpiry.pid, ServerStatusRpc.status(session).pid)
                    }
                    assertEquals(
                        listOf("hello", "file.write", "server.status", "server.status"),
                        droppingTransport.sentMethods,
                    )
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
