package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.requireIsolatedCoreExecutable
import jp.ydog.herdr.kt.rpc.generated.FileReadRpc
import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.MachineListRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRenameRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRmRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerRestartRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStopRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutAbortRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutBeginRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutChunkRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutFinishRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class RemainingBindingsCoreInteropTest {
    @Test
    fun putChunksAssembleAFileAndAbortDiscardsAnother(): Unit =
        runBlocking {
            val session = connectToPinnedCore(framed = true)
            val addresses = mutableListOf<String>()
            try {
                val live = TerminalRunRpc.run(session, argv = Optional.Value(listOf("/bin/sh", "-c", "sleep 30")))
                addresses += live.address
                val payload = "chunked put payload\nsecond line\n"
                val transfer =
                    java.util.UUID
                        .randomUUID()
                        .toString()
                        .replace("-", "")
                val abortedTransfer =
                    java.util.UUID
                        .randomUUID()
                        .toString()
                        .replace("-", "")
                val payloadBytes = payload.encodeToByteArray()
                val firstHalf = payloadBytes.copyOfRange(0, payloadBytes.size / 2)
                val secondHalf = payloadBytes.copyOfRange(firstHalf.size, payloadBytes.size)
                val begun =
                    TerminalPutBeginRpc.putBegin(
                        session,
                        bytes = payloadBytes.size.toULong(),
                        name = "chunked.txt",
                        terminal = live.address,
                        transfer = transfer,
                    )
                assertEquals(transfer, begun.transfer)
                val firstPiece =
                    TerminalPutChunkRpc.putChunk(
                        session,
                        data = Base64.getEncoder().encodeToString(firstHalf),
                        offset = 0uL,
                        transfer = transfer,
                    )
                assertEquals(firstHalf.size.toULong(), firstPiece.bytes)
                val secondPiece =
                    TerminalPutChunkRpc.putChunk(
                        session,
                        data = Base64.getEncoder().encodeToString(secondHalf),
                        offset = firstHalf.size.toULong(),
                        transfer = transfer,
                    )
                assertEquals(payloadBytes.size.toULong(), secondPiece.bytes)
                val finished = TerminalPutFinishRpc.putFinish(session, transfer = transfer)
                assertEquals(payloadBytes.size.toULong(), finished.bytes)
                assertTrue(finished.path.endsWith("chunked.txt"), "unexpected path ${finished.path}")
                assertEquals(payload, FileReadRpc.read(session, path = finished.path).text)

                assertAbortedPutLeavesNoFile(session, live.address, abortedTransfer, finished.path)
            } finally {
                for (address in addresses) {
                    runCatching { TerminalKillRpc.kill(session, terminal = address) }
                    runCatching { TerminalRmRpc.rm(session, terminal = address) }
                }
                session.close()
            }
        }

    @Test
    fun machineBindingsAddConnectRenameAndRemoveASecondPinnedCore() =
        runBlocking {
            val peer = IsolatedCore.start()
            try {
                machineLifecycle(peer)
            } finally {
                peer.close()
            }
        }

    private suspend fun machineLifecycle(peer: IsolatedCore) {
        val session = connectToPinnedCore()
        try {
            val added =
                MachineAddRpc.add(
                    session,
                    name = OptionalNullable.Value("peer"),
                    via = OptionalNullable.Value(peer.viaScript.toString()),
                )
            assertEquals("peer", added.name)
            assertEquals(Optional.Value(true), added.via)
            assertEquals(OptionalNullable.Null, added.session)
            assertEquals(peer.viaScript.toString(), added.target)

            val view = MachineConnectRpc.connect(session, machine = "peer")
            assertEquals("peer", view.name)
            assertTrue(view.state.isNotBlank())

            val listed = MachineListRpc.list(session)
            assertTrue(listed.machines.any { it.name == "peer" }, "peer is not listed")

            val renamed = MachineRenameRpc.rename(session, machine = "peer", newName = "peer-renamed")
            assertEquals("peer-renamed", renamed.name)
            assertEquals("peer-renamed", MachineRmRpc.rm(session, machine = "peer-renamed").removed)
            assertTrue(MachineListRpc.list(session).machines.none { it.name.startsWith("peer") })
        } finally {
            runCatching { MachineRmRpc.rm(session, machine = "peer") }
            runCatching { MachineRmRpc.rm(session, machine = "peer-renamed") }
            session.close()
        }
    }

    @Test
    fun serverStopStopsAnIsolatedCoreAndEndsTheSession(): Unit =
        runBlocking {
            val core = IsolatedCore.start()
            try {
                val session =
                    HerdrSession.connect(
                        LocalProcessTransport.start(core.connectConfig()),
                    )
                try {
                    assertTrue(ServerStopRpc.stop(session).stopped)
                    assertFailsWith<SessionException> { session.call("server.status") }
                } finally {
                    session.close()
                }
                assertNotEquals(core.pid, core.awaitReplacement(), "the stopped Core still serves the session")
            } finally {
                core.close()
            }
        }

    @Test
    fun serverRestartReplacesTheIsolatedCoreProcess() =
        runBlocking {
            val core = IsolatedCore.start()
            val originalPid = core.pid
            try {
                val session =
                    HerdrSession.connect(
                        LocalProcessTransport.start(core.connectConfig()),
                    )
                try {
                    assertTrue(ServerRestartRpc.restart(session).stopped)
                } finally {
                    session.close()
                }
                assertNotEquals(originalPid, core.awaitReplacement())
            } finally {
                core.close()
            }
        }
}

private suspend fun assertAbortedPutLeavesNoFile(
    session: HerdrSession,
    terminal: String,
    transfer: String,
    landedPath: String,
) {
    TerminalPutBeginRpc.putBegin(
        session,
        bytes = 4uL,
        name = "aborted.txt",
        terminal = terminal,
        transfer = transfer,
    )
    TerminalPutChunkRpc.putChunk(
        session,
        data = Base64.getEncoder().encodeToString("gone".encodeToByteArray()),
        offset = 0uL,
        transfer = transfer,
    )
    TerminalPutAbortRpc.putAbort(session, transfer = transfer)
    val abortedPath = landedPath.replaceAfterLast('/', "aborted.txt")
    assertEquals(landedPath.substringBeforeLast('/'), abortedPath.substringBeforeLast('/'))
    val failure = assertFailsWith<RpcException> { FileReadRpc.read(session, path = abortedPath) }
    assertEquals("not_found", (failure.data as JsonObject).getValue("kind").jsonPrimitive.content)
}

private suspend fun connectToPinnedCore(framed: Boolean = false): HerdrSession {
    val systemEnvironment = System.getenv()
    assumeTrue(
        "Run this test through scripts/build-03/lifecycle.py",
        "HERDR_CORE_EXECUTABLE" in systemEnvironment,
    )
    return HerdrSession.connect(LocalProcessTransport.start(pinnedCoreConfig()), framed = framed)
}

private fun pinnedCoreConfig(): LocalProcessConfig {
    val systemEnvironment = System.getenv()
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

private class IsolatedCore(
    val root: Path,
    val pid: Long,
    val environment: Map<String, String>,
) {
    val viaScript: Path = root.resolve("reach-peer.sh")
    private val sessionSocket: Path =
        Path.of(
            environment.getValue("XDG_RUNTIME_DIR"),
            "herdr-core",
            environment.getValue("HC_SESSION") + ".sock",
        )

    fun connectConfig(): LocalProcessConfig =
        LocalProcessConfig(
            executable = executable(),
            arguments = listOf("connect"),
            environment = environment,
        )

    fun awaitReplacement(): Long {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadline) {
            status()?.let { current ->
                val currentPid =
                    current
                        .getValue("pid")
                        .jsonPrimitive.content
                        .toLong()
                if (currentPid != pid) return currentPid
            }
            Thread.sleep(50)
        }
        throw AssertionError("the Core still serves the session as PID $pid")
    }

    fun stop() {
        runCoreCommand("server", "stop")
    }

    fun close() {
        runCatching { stop() }
        awaitSocketGone()
        assertFalse(Files.exists(sessionSocket), "isolated Core still serves $sessionSocket")
        Files.walkFileTree(
            root,
            object : java.nio.file.SimpleFileVisitor<Path>() {
                override fun visitFile(
                    file: Path,
                    attrs: java.nio.file.attribute.BasicFileAttributes,
                ): java.nio.file.FileVisitResult {
                    Files.deleteIfExists(file)
                    return java.nio.file.FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(
                    dir: Path,
                    error: java.io.IOException?,
                ): java.nio.file.FileVisitResult {
                    Files.deleteIfExists(dir)
                    return java.nio.file.FileVisitResult.CONTINUE
                }
            },
        )
    }

    private fun awaitSocketGone() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (Files.exists(sessionSocket) && System.nanoTime() < deadline) {
            Thread.sleep(50)
        }
        if (Files.exists(sessionSocket)) {
            runCatching { stop() }
            while (Files.exists(sessionSocket) && System.nanoTime() < deadline) {
                Thread.sleep(50)
            }
        }
    }

    private fun status(): kotlinx.serialization.json.JsonObject? {
        val result = runCoreCommand("server", "status")
        if (result.exitCode != 0) return null
        return Json.parseToJsonElement(result.stdout).jsonObject
    }

    private fun executable(): String = System.getenv().getValue("HERDR_CORE_EXECUTABLE")

    private fun runCoreCommand(vararg arguments: String): CoreCommand {
        val process =
            ProcessBuilder(listOf(executable()) + arguments)
                .apply {
                    environment().clear()
                    environment().putAll(environment)
                }.start()
        assertTrue(process.waitFor(10, TimeUnit.SECONDS), "hc ${arguments.joinToString(" ")} timed out")
        val stdout = process.inputStream.bufferedReader().use { it.readText() }
        val stderr = process.errorStream.bufferedReader().use { it.readText() }
        return CoreCommand(process.exitValue(), stdout, stderr)
    }

    private data class CoreCommand(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
    )

    companion object {
        fun start(): IsolatedCore {
            assumeTrue(
                "Run this test through scripts/build-03/lifecycle.py",
                "HERDR_CORE_EXECUTABLE" in System.getenv(),
            )
            val executable = requireIsolatedCoreExecutable(System.getenv())
            val root = Files.createTempDirectory(Path.of(System.getProperty("java.io.tmpdir")), "rpc03-core-")
            val environment = isolatedEnvironment(root, executable)
            writeViaScript(root, environment)
            return IsolatedCore(root, startServer(executable, environment), environment)
        }

        private fun startServer(
            executable: String,
            environment: Map<String, String>,
        ): Long {
            val started =
                ProcessBuilder(listOf(executable, "server", "start"))
                    .apply {
                        environment().clear()
                        environment().putAll(environment)
                    }.start()
            assertTrue(started.waitFor(10, TimeUnit.SECONDS), "hc server start timed out")
            val stdout = started.inputStream.bufferedReader().use { it.readText() }
            val stderr = started.errorStream.bufferedReader().use { it.readText() }
            assertEquals(0, started.exitValue(), "hc server start failed: $stderr")
            return Json
                .parseToJsonElement(stdout)
                .jsonObject
                .getValue("pid")
                .jsonPrimitive.content
                .toLong()
        }

        private fun isolatedEnvironment(
            root: Path,
            executable: String,
        ): Map<String, String> {
            for (directory in listOf("home", "run", "state", "config", "cache", "data")) {
                Files.createDirectory(root.resolve(directory))
            }
            val bin = Files.createDirectory(root.resolve("bin"))
            Files.createSymbolicLink(bin.resolve("herdr-core"), Path.of(executable))
            return mapOf(
                "PATH" to (System.getenv("PATH") ?: "/usr/bin:/bin"),
                "LANG" to "C.UTF-8",
                "HOME" to root.resolve("home").toString(),
                "XDG_RUNTIME_DIR" to root.resolve("run").toString(),
                "XDG_STATE_HOME" to root.resolve("state").toString(),
                "XDG_CONFIG_HOME" to root.resolve("config").toString(),
                "XDG_CACHE_HOME" to root.resolve("cache").toString(),
                "XDG_DATA_HOME" to root.resolve("data").toString(),
                "HC_SESSION" to "rpc03-" +
                    java.util.UUID
                        .randomUUID()
                        .toString()
                        .take(8),
            )
        }

        private fun writeViaScript(
            root: Path,
            environment: Map<String, String>,
        ) {
            val viaScript = root.resolve("reach-peer.sh")
            val names =
                listOf(
                    "HOME",
                    "XDG_RUNTIME_DIR",
                    "XDG_STATE_HOME",
                    "XDG_CONFIG_HOME",
                    "XDG_CACHE_HOME",
                    "XDG_DATA_HOME",
                    "HC_SESSION",
                )
            val exports =
                names.joinToString(" ") { name -> "$name=\"${environment.getValue(name)}\"" }
            Files.writeString(
                viaScript,
                """
                #!/bin/sh
                $exports
                export HOME XDG_RUNTIME_DIR XDG_STATE_HOME XDG_CONFIG_HOME XDG_CACHE_HOME XDG_DATA_HOME
                export HC_SESSION
                PATH="${root.resolve("bin")}:${"$"}PATH"
                export PATH
                exec /bin/sh -c "${"$"}1"
                """.trimIndent() + "\n",
            )
            Files.setPosixFilePermissions(
                viaScript,
                PosixFilePermissions.fromString("rwx------"),
            )
        }
    }
}
