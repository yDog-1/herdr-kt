package jp.ydog.herdr.kt.transport

import jp.ydog.herdr.kt.stopIsolatedCoreServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LocalProcessTransportTest {
    @Test
    fun exchangesHelloWithPinnedCoreOverLocalConnect() {
        val executable = System.getenv("HERDR_CORE_EXECUTABLE")
        org.junit.Assume.assumeTrue("Run with the pinned Core fixture", executable != null)
        isolatedFixture { env ->
            val root = File(env.getValue("HOME")).parentFile
            val coreEnvironment =
                env +
                    mapOf(
                        "HC_SESSION" to "local-${root.name.takeLast(8)}",
                        "XDG_RUNTIME_DIR" to root.resolve("run").apply { mkdirs() }.absolutePath,
                        "XDG_STATE_HOME" to root.resolve("state").apply { mkdirs() }.absolutePath,
                        "XDG_CACHE_HOME" to root.resolve("cache").apply { mkdirs() }.absolutePath,
                        "XDG_DATA_HOME" to root.resolve("data").apply { mkdirs() }.absolutePath,
                    )
            val transport =
                LocalProcessTransport.start(
                    LocalProcessConfig(executable, arguments = listOf("connect"), environment = coreEnvironment),
                )
            try {
                val request =
                    """{"jsonrpc":"2.0","id":73,"method":"hello","params":{}}""".encodeToByteArray() +
                        byteArrayOf('\n'.code.toByte())
                assertEquals(request.size, withTimeout(DEADLINE_MS) { transport.write(request) })
                val response = readLine(transport)
                val result =
                    Json
                        .parseToJsonElement(response)
                        .jsonObject
                        .getValue("result")
                        .jsonObject
                assertEquals("0.1.23", result.getValue("version").jsonPrimitive.content)
                assertEquals("1", result.getValue("generation").jsonPrimitive.content)
            } finally {
                transport.close()
                stopIsolatedCoreServer(executable, coreEnvironment)
            }
        }
    }

    @Test
    fun preservesByteStreamAcrossReadsAndWritesAndRetainsStartupOutput() =
        isolatedFixture { env ->
            val transport = start("echo", env, maxWriteBytes = 2)
            try {
                val startup = ByteArray(3)
                readExactly(transport, startup)
                assertContentEquals(byteArrayOf(0, 0xff.toByte(), 10), startup)
                val request = byteArrayOf(1, 2, 3, 4, 5)
                withTimeout(DEADLINE_MS) { transport.writeFully(request, 1, 3) }
                val response = ByteArray(3)
                readExactly(transport, response)
                assertContentEquals(byteArrayOf(2, 3, 4), response)
            } finally {
                transport.close()
            }
        }

    @Test
    fun preservesShortReadsWhenTheChildEmitsAByteBeforeWaitingForInput() =
        isolatedFixture { env ->
            val transport = start("fragmented", env, maxReadBytes = 1)
            try {
                val received = ByteArray(2)
                assertEquals(1, withTimeout(DEADLINE_MS) { transport.read(received, 0, received.size) })
                assertEquals('A'.code.toByte(), received[0])
                assertEquals(1, withTimeout(DEADLINE_MS) { transport.write(byteArrayOf(1), 0, 1) })
                assertEquals(1, withTimeout(DEADLINE_MS) { transport.read(received, 1, 1) })
                assertContentEquals(byteArrayOf('A'.code.toByte(), 'B'.code.toByte()), received)
            } finally {
                transport.close()
            }
        }

    @Test
    fun reportsEofAndPreservesNonzeroProcessExitStatus() =
        isolatedFixture { env ->
            val transport = start("exit", env)
            val bytes = ByteArray(1)
            assertEquals(-1, withTimeout(DEADLINE_MS) { transport.read(bytes, 0, 1) })
            assertEquals(23, transport.awaitExit())
            assertFailsWith<ProcessTransportException> { transport.write(byteArrayOf(1)) }
            transport.close()
        }

    @Test
    fun blockedReadsOnOtherConnectionsCannotStarveAWrite() =
        isolatedFixture { env ->
            val transports = List(40) { start("await-write", env) }
            try {
                for (transport in transports) {
                    val ready = ByteArray(1)
                    assertEquals(1, withTimeout(DEADLINE_MS) { transport.read(ready, 0, 1) })
                }
                val readers =
                    transports.map { transport ->
                        async(start = CoroutineStart.UNDISPATCHED) { transport.read(ByteArray(1), 0, 1) }
                    }
                assertEquals(1, withTimeout(DEADLINE_MS) { transports.first().write(byteArrayOf(1), 0, 1) })
                assertEquals(1, withTimeout(DEADLINE_MS) { readers.first().await() })
                transports.drop(1).forEach { it.close() }
                readers.drop(1).forEach { reader -> reader.cancelAndJoin() }
            } finally {
                transports.forEach { it.close() }
            }
        }

    @Test
    fun concurrentExitWaitersDoNotConsumeTheIoWorkerPool() =
        isolatedFixture { env ->
            val transport = start("delayed-exit", env)
            val waiters = List(40) { async { transport.awaitExit() } }
            assertTrue(withTimeout(DEADLINE_MS) { waiters.awaitAll() }.all { it == 0 })
            transport.close()
        }

    @Test
    fun cancellationDoesNotMutateCallerBufferWhenShutdownProducesOutput() =
        isolatedFixture { env ->
            val transport = start("shutdown-output", env)
            val ready = ByteArray(1)
            assertEquals(1, withTimeout(DEADLINE_MS) { transport.read(ready, 0, 1) })
            val destination = byteArrayOf(42)
            val reader = async(start = CoroutineStart.UNDISPATCHED) { transport.read(destination, 0, 1) }
            reader.cancelAndJoin()
            assertContentEquals(byteArrayOf(42), destination)
            assertTrue(withTimeout(DEADLINE_MS) { transport.awaitExit() } >= 0)
        }

    @Test
    fun cancellationOfBlockedReadTerminatesOwnedChild() =
        isolatedFixture { env ->
            val transport = start("block", env)
            val ready = ByteArray(1)
            assertEquals(1, withTimeout(DEADLINE_MS) { transport.read(ready, 0, 1) })
            val reader = async(start = CoroutineStart.UNDISPATCHED) { transport.read(ByteArray(1), 0, 1) }
            reader.cancelAndJoin()
            assertTrue(withTimeout(DEADLINE_MS) { transport.awaitExit() } >= 0)
        }

    @Test
    fun timeoutOfBlockedReadTerminatesOwnedChild() =
        isolatedFixture { env ->
            val transport = start("block", env)
            val ready = ByteArray(1)
            assertEquals(1, withTimeout(DEADLINE_MS) { transport.read(ready, 0, 1) })
            assertFailsWith<TimeoutCancellationException> {
                withTimeout(100) { transport.read(ByteArray(1), 0, 1) }
            }
            assertTrue(withTimeout(DEADLINE_MS) { transport.awaitExit() } >= 0)
        }

    @Test
    fun closeCompletesQueuedReadsInsteadOfAbandoningTheirContinuations() =
        isolatedFixture { env ->
            val transport = start("block", env)
            val ready = ByteArray(1)
            assertEquals(1, withTimeout(DEADLINE_MS) { transport.read(ready, 0, 1) })
            val readers =
                List(3) {
                    async(start = CoroutineStart.UNDISPATCHED) {
                        runCatching { transport.read(ByteArray(1), 0, 1) }
                    }
                }
            transport.close()
            assertTrue(
                withTimeout(DEADLINE_MS) { readers.awaitAll() }
                    .all { it.getOrNull() == -1 || it.exceptionOrNull() is ProcessTransportException },
            )
        }

    @Test
    fun closeIsIdempotentAndClosesBlockedRead() =
        isolatedFixture { env ->
            val transport = start("block", env)
            val ready = ByteArray(1)
            assertEquals(1, withTimeout(DEADLINE_MS) { transport.read(ready, 0, 1) })
            val reader =
                async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { transport.read(ByteArray(1), 0, 1) }
                }
            transport.close()
            transport.close()
            val readResult = withTimeout(DEADLINE_MS) { reader.await() }
            assertTrue(readResult.getOrNull() == -1 || readResult.isFailure)
            val exitCode = withTimeout(DEADLINE_MS) { transport.awaitExit() }
            assertTrue(exitCode >= 0)
        }

    @Test
    fun interruptedCloseForcesTerminationBeforeClosingBlockedPipes() =
        isolatedFixture { env ->
            val transport = start("stuck-write", env, maxPendingWrites = 1)
            val pid = readLine(transport).toLong()
            val writer =
                async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { transport.write(ByteArray(1024 * 1024), 0, 1024 * 1024) }
                }
            var closeFailure: Throwable? = null
            var interruptRestored = false
            val closer =
                Thread({
                    try {
                        transport.close()
                    } catch (failure: Throwable) {
                        closeFailure = failure
                    }
                    interruptRestored = Thread.currentThread().isInterrupted
                }, "test-interrupted-close")
            try {
                assertFailsWith<TimeoutCancellationException> { withTimeout(100) { writer.await() } }
                closer.start()
                val deadline = System.nanoTime() + DEADLINE_MS * 1_000_000
                while (closer.state != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) Thread.yield()
                assertEquals(Thread.State.TIMED_WAITING, closer.state)
                closer.interrupt()
                closer.join(DEADLINE_MS)
                assertTrue(!closer.isAlive)
                assertEquals(null, closeFailure)
                assertTrue(interruptRestored)
                assertTrue(
                    ProcessHandle
                        .of(pid)
                        .map { it.isAlive }
                        .orElse(false)
                        .not(),
                )
            } finally {
                ProcessHandle.of(pid).ifPresent { it.destroyForcibly() }
                if (closer.isAlive) closer.join(DEADLINE_MS)
                transport.close()
                writer.cancelAndJoin()
            }
        }

    @Test
    fun readByteAndPendingOperationLimitsAreEnforced() =
        isolatedFixture { env ->
            val transport = start("block", env, maxPendingReads = 1, maxReadBytes = 1)
            val ready = ByteArray(1)
            assertEquals(1, withTimeout(DEADLINE_MS) { transport.read(ready, 0, 1) })
            val reader =
                async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { transport.read(ByteArray(1), 0, 1) }
                }
            try {
                assertFailsWith<ProcessTransportException> { transport.read(ByteArray(1), 0, 1) }
            } finally {
                transport.close()
            }
            assertTrue(withTimeout(DEADLINE_MS) { reader.await() }.getOrNull() == -1)
        }

    @Test
    fun stalledChildCannotAccumulateUnboundedWriteCopies() =
        isolatedFixture { env ->
            val transport = start("stuck-write", env, maxPendingWrites = 1)
            val pid = readLine(transport).toLong()
            val writer =
                async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { transport.write(ByteArray(1024 * 1024), 0, 1024 * 1024) }
                }
            try {
                assertFailsWith<TimeoutCancellationException> { withTimeout(100) { writer.await() } }
                assertFailsWith<ProcessTransportException> { transport.write(byteArrayOf(7), 0, 1) }
            } finally {
                ProcessHandle.of(pid).ifPresent { it.destroyForcibly() }
                transport.close()
                writer.cancelAndJoin()
            }
        }

    @Test
    fun closeEscalatesWithoutWaitingForBlockedProcessPipeWrites() =
        isolatedFixture { env ->
            val transport = start("stuck-write", env, maxWriteBytes = LocalProcessConfig.MAX_IO_BYTES)
            val pid = readLine(transport).toLong()
            val writer =
                async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { transport.write(ByteArray(16 * 1024 * 1024), 0, 16 * 1024 * 1024) }
                }
            try {
                val writeFailure =
                    runCatching { withTimeout(100) { writer.await() } }.exceptionOrNull()
                assertTrue(
                    writeFailure is TimeoutCancellationException,
                    "Expected a blocked write, got $writeFailure; stderr=${transport.stderrTail().decodeToString()}",
                )
                withTimeout(DEADLINE_MS) { withContext(Dispatchers.IO) { transport.close() } }
                assertTrue(
                    ProcessHandle
                        .of(pid)
                        .map { it.isAlive }
                        .orElse(false)
                        .not(),
                )
            } finally {
                ProcessHandle.of(pid).ifPresent { it.destroyForcibly() }
                transport.close()
                writer.cancelAndJoin()
            }
        }

    @Test
    fun continuouslyDrainsStderrWithoutGrowingDiagnosticTail() =
        isolatedFixture { env ->
            val transport = start("stderr", env, stderrTailBytes = 64)
            assertEquals(-1, withTimeout(DEADLINE_MS) { transport.read(ByteArray(1), 0, 1) })
            withTimeout(DEADLINE_MS) { transport.awaitExit() }
            assertEquals(64, transport.stderrTail().size)
            assertTrue(transport.stderrTail().all { it == 'e'.code.toByte() })
            transport.close()
        }

    @Test
    fun snapshotsMutableConfigurationBeforeValidationCanBeBypassed() =
        isolatedFixture { env ->
            val arguments = mutableListOf("echo")
            val environment = env.toMutableMap()
            val config = LocalProcessConfig(javaExecutable(), arguments, environment)
            arguments[0] = "\u0000"
            environment["HC_SESSION"] = "\u0000"
            assertEquals(listOf("echo"), config.arguments)
            assertEquals(env, config.environment)
        }

    @Test
    fun rejectsMissingExecutableWithoutLeakingConfiguration() =
        isolatedFixture { env ->
            val secret = "transport-secret-canary"
            val error =
                assertFailsWith<ProcessTransportException> {
                    LocalProcessTransport.start(
                        LocalProcessConfig("missing-herdr-executable", environment = env + ("SECRET" to secret)),
                    )
                }
            assertTrue(secret !in error.message.orEmpty())
        }

    @Test
    fun validatesCommandAndZeroLengthRangesAtBoundary() =
        isolatedFixture { env ->
            assertFailsWith<IllegalArgumentException> { LocalProcessConfig("") }
            assertFailsWith<IllegalArgumentException> {
                LocalProcessConfig("hc", stderrTailBytes = LocalProcessConfig.MAX_STDERR_TAIL_BYTES + 1)
            }
            assertFailsWith<IllegalArgumentException> {
                LocalProcessConfig("hc", terminationGraceMillis = LocalProcessConfig.MAX_TERMINATION_GRACE_MILLIS + 1)
            }
            assertFailsWith<IllegalArgumentException> { LocalProcessConfig("hc", maxPendingReads = 0) }
            assertFailsWith<IllegalArgumentException> {
                LocalProcessConfig("hc", maxWriteBytes = LocalProcessConfig.MAX_IO_BYTES + 1)
            }
            val transport = start("block", env)
            try {
                assertEquals(0, transport.read(ByteArray(1), 0, 0))
                assertEquals(0, transport.write(ByteArray(1), 0, 0))
                assertFailsWith<IndexOutOfBoundsException> { transport.read(ByteArray(1), -1, 1) }
            } finally {
                transport.close()
            }
        }

    private suspend fun readLine(transport: ByteStreamTransport): String {
        val bytes = mutableListOf<Byte>()
        while (true) {
            val byte = ByteArray(1)
            assertEquals(1, withTimeout(DEADLINE_MS) { transport.read(byte, 0, 1) })
            if (byte[0] == '\n'.code.toByte()) return bytes.toByteArray().decodeToString()
            bytes += byte[0]
        }
    }

    @Suppress("RedundantSuspendModifier")
    private suspend fun readExactly(
        transport: ByteStreamTransport,
        destination: ByteArray,
    ) {
        var offset = 0
        while (offset < destination.size) {
            val count = withTimeout(DEADLINE_MS) { transport.read(destination, offset, destination.size - offset) }
            assertTrue(count > 0, "unexpected EOF after $offset bytes")
            offset += count
        }
    }

    private suspend fun start(
        mode: String,
        environment: Map<String, String>,
        stderrTailBytes: Int = 128,
        maxPendingReads: Int = LocalProcessConfig.DEFAULT_MAX_PENDING_READS,
        maxPendingWrites: Int = LocalProcessConfig.DEFAULT_MAX_PENDING_WRITES,
        maxReadBytes: Int = LocalProcessConfig.DEFAULT_MAX_READ_BYTES,
        maxWriteBytes: Int = LocalProcessConfig.DEFAULT_MAX_WRITE_BYTES,
    ) = LocalProcessTransport.start(
        LocalProcessConfig(
            executable = javaExecutable(),
            arguments = listOf("-cp", System.getProperty("java.class.path"), Fixture::class.java.name, mode),
            environment = environment,
            stderrTailBytes = stderrTailBytes,
            terminationGraceMillis = 100,
            maxPendingReads = maxPendingReads,
            maxPendingWrites = maxPendingWrites,
            maxReadBytes = maxReadBytes,
            maxWriteBytes = maxWriteBytes,
        ),
    )

    private fun isolatedFixture(block: suspend CoroutineScope.(Map<String, String>) -> Unit) =
        runBlocking {
            val root = Files.createTempDirectory("herdr-local-transport-").toFile()
            try {
                block(this, isolatedEnvironment(root))
            } finally {
                root.deleteRecursively()
            }
        }

    private fun isolatedEnvironment(root: File): Map<String, String> {
        val home = root.resolve("home").apply { mkdirs() }
        val xdg = root.resolve("xdg").apply { mkdirs() }
        return mapOf(
            "HOME" to home.absolutePath,
            "XDG_CONFIG_HOME" to xdg.absolutePath,
            "HC_SESSION" to "test-${root.name}",
        )
    }

    private fun javaExecutable(): String = File(System.getProperty("java.home"), "bin/java").absolutePath

    companion object {
        private const val DEADLINE_MS = 5_000L
    }
}

object Fixture {
    @JvmStatic
    fun main(args: Array<String>) {
        when (args.single()) {
            "echo" -> echo()
            "exit" -> kotlin.system.exitProcess(EXIT_CODE)
            "delayed-exit" -> Thread.sleep(DELAY_MILLIS)
            "await-write" -> awaitWrite()
            "protocol" -> protocol()
            "fragmented" -> fragmented()
            "shutdown-output" -> shutdownOutput()
            "block" -> block()
            "stuck-write" -> stuckWrite()
            "stderr" -> floodStandardError()
        }
    }

    private fun echo() {
        System.out.write(STARTUP_BYTES)
        System.out.flush()
        repeat(STARTUP_BYTES.size) { System.out.write(System.`in`.read()) }
        System.out.flush()
    }

    private fun protocol() {
        System.err.write("remote-diagnostic\n".encodeToByteArray())
        System.err.flush()
        echo()
    }

    private fun awaitWrite() {
        System.out.write('r'.code)
        System.out.flush()
        if (System.`in`.read() >= 0) {
            System.out.write('x'.code)
            System.out.flush()
        }
    }

    private fun fragmented() {
        System.out.write('A'.code)
        System.out.flush()
        if (System.`in`.read() == 1) {
            System.out.write('B'.code)
            System.out.flush()
        }
    }

    private fun block() {
        System.out.write('r'.code)
        System.out.flush()
        System.`in`.read()
    }

    private fun stuckWrite() {
        Runtime.getRuntime().addShutdownHook(Thread { sleepForever() })
        System.out.write("${ProcessHandle.current().pid()}\n".encodeToByteArray())
        System.out.flush()
        sleepForever()
    }

    private fun floodStandardError() {
        repeat(STDERR_BYTES) { System.err.write('e'.code) }
        System.err.flush()
    }

    private fun shutdownOutput() {
        Runtime.getRuntime().addShutdownHook(
            Thread {
                System.out.write('X'.code)
                System.out.flush()
                sleepForever()
            },
        )
        System.out.write('r'.code)
        System.out.flush()
        System.`in`.read()
    }

    private fun sleepForever() {
        while (true) Thread.sleep(LONG_SLEEP_MILLIS)
    }

    private val STARTUP_BYTES = byteArrayOf(0, 0xff.toByte(), 10)
    private const val EXIT_CODE = 23
    private const val DELAY_MILLIS = 200L
    private const val STDERR_BYTES = 1_000_000
    private const val LONG_SLEEP_MILLIS = 10_000L
}
