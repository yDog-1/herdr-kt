package jp.ydog.herdr.kt.transport.ssh

import com.jcraft.jsch.JSch
import com.jcraft.jsch.Logger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val PASSWORD_MARKER = "synthetic-password-success-4b21"
private const val TRAFFIC_MARKER = "synthetic-exec-traffic-90d3"
private const val LOG_CONTROL = "harmless-diagnostic-control-12a7"
private const val MAX_CHILD_OUTPUT = 1_048_576

class SshPasswordDiagnosticsTest {
    @Test
    fun successfulPasswordKeepsCredentialsAndTrafficOutOfDiagnosticsAndPersistsOnlyThePublicHostKey() {
        val root = Files.createTempDirectory("herdr-password-diagnostics-")
        try {
            val home = Files.createDirectory(root.resolve("home"))
            val tmp = Files.createDirectory(root.resolve("tmp"))
            val fixture = Files.createDirectory(root.resolve("fixture"))
            val output = fixture.resolve("child-output")
            val child =
                ProcessBuilder(
                    File(System.getProperty("java.home"), "bin/java").absolutePath,
                    "-Duser.home=$home",
                    "-Djava.io.tmpdir=$tmp",
                    "-cp",
                    checkNotNull(System.getProperty("herdr.test.classpath")),
                    PasswordDiagnosticsChild::class.java.name,
                    fixture.toString(),
                ).redirectErrorStream(true)
                    .redirectOutput(output.toFile())
                    .apply { environment()["HOME"] = home.toString() }
                    .start()
            val completed = child.waitFor(60, TimeUnit.SECONDS)
            if (!completed) {
                child.destroyForcibly()
                child.waitFor()
            }
            assertTrue(completed, "isolated child timed out")
            val bytes = Files.newInputStream(output).use { it.readNBytes(MAX_CHILD_OUTPUT + 1) }
            assertTrue(bytes.size <= MAX_CHILD_OUTPUT, "child output exceeded limit")
            val diagnostics = bytes.toString(Charsets.UTF_8)
            assertTrue(LOG_CONTROL in diagnostics, "harmless diagnostic was not captured")
            assertTrue(PASSWORD_MARKER !in diagnostics, "password reached child diagnostics")
            assertTrue(TRAFFIC_MARKER !in diagnostics, "traffic reached child diagnostics")
            val failure =
                when {
                    "synthetic marker reached caller logger" in diagnostics -> "synthetic marker reached caller logger"
                    "known_hosts contained unexpected data" in diagnostics -> "known_hosts contained unexpected data"
                    else -> "isolated child failed; output suppressed"
                }
            assertEquals(0, child.exitValue(), failure)
            assertTrue("password diagnostic cases completed" in diagnostics, "child did not complete")
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}

internal object PasswordDiagnosticsChild {
    @JvmStatic
    fun main(args: Array<String>) =
        runBlocking {
            val fixture = Path.of(args.single())
            val sdkRoot = Files.createDirectory(fixture.resolve("sdk"))
            val knownHosts = sdkRoot.resolve("known_hosts")
            val store = KnownHostsFile.load(knownHosts)
            val server =
                EmbeddedSshServer.start(
                    fixture.resolve("server"),
                    password = PASSWORD_MARKER,
                    immediateOutput = TRAFFIC_MARKER.toByteArray(),
                )
            try {
                val config =
                    SshExecConfig(
                        host = "127.0.0.1",
                        user = "tester",
                        port = server.port,
                        credentials = SshCredentials.Password { PASSWORD_MARKER.toCharArray() },
                        hostKeys = SshHostKeyVerification(store, UnknownHostKeyPolicy.REGISTER_ON_FIRST_USE),
                    )
                println(LOG_CONTROL)
                val previous = JSch.getLogger()
                connectAndRead(config)
                check(JSch.getLogger() === previous) { "SDK replaced default logger" }
                check(server.authenticationAttempts > 0 && server.commandStarts == 1)
                val messages = ConcurrentLinkedQueue<String>()
                val logger =
                    object : Logger {
                        override fun isEnabled(level: Int): Boolean = true

                        override fun log(
                            level: Int,
                            message: String,
                        ) {
                            messages.add(message)
                        }

                        override fun log(
                            level: Int,
                            message: String,
                            cause: Throwable,
                        ) {
                            messages.add(message)
                            messages.add(cause.stackTraceToString())
                        }
                    }
                JSch.setLogger(logger)
                try {
                    connectAndRead(config)
                    check(JSch.getLogger() === logger) { "SDK replaced caller logger" }
                    check(messages.isNotEmpty()) { "caller logger did not receive connection diagnostics" }
                    if (System.getenv("HERDR_DIAGNOSTIC_INJECT") == "logger") messages.add(PASSWORD_MARKER)
                    check(messages.none { PASSWORD_MARKER in it || TRAFFIC_MARKER in it }) {
                        "synthetic marker reached caller logger"
                    }
                } finally {
                    JSch.setLogger(previous)
                }
                check(server.authenticationAttempts >= 2 && server.commandStarts == 2)
                if (System.getenv("HERDR_DIAGNOSTIC_INJECT") == "hosts") {
                    Files.writeString(knownHosts, "unexpected", java.nio.file.StandardOpenOption.APPEND)
                }
                checkKnownHosts(server, sdkRoot, knownHosts)
                if (System.getenv("HERDR_DIAGNOSTIC_INJECT") == "output") println(TRAFFIC_MARKER)
                println("password diagnostic cases completed")
            } finally {
                server.close()
            }
        }

    private fun checkKnownHosts(
        server: EmbeddedSshServer,
        sdkRoot: Path,
        knownHosts: Path,
    ) {
        val key = server.hostKey
        val encodedKey = Base64.getEncoder().encodeToString(key.blob())
        val expected = "[127.0.0.1]:${server.port} ${key.algorithm} $encodedKey\n"
        check(Files.readString(knownHosts) == expected) { "known_hosts contained unexpected data" }
        val reloaded = KnownHostsFile.load(knownHosts).keys("127.0.0.1", server.port).single()
        check(reloaded.fingerprint == key.fingerprint)
        Files.list(sdkRoot).use { files ->
            check(files.map { it.fileName.toString() }.toList() == listOf("known_hosts")) {
                "unexpected SDK output filenames"
            }
        }
    }

    private suspend fun connectAndRead(config: SshExecConfig) {
        val transport = SshExecTransport.open(config)
        try {
            val expected = TRAFFIC_MARKER.toByteArray()
            val actual = ByteArray(expected.size)
            var offset = 0
            withTimeout(10_000) {
                while (offset < actual.size) {
                    val count = transport.read(actual, offset, actual.size - offset)
                    check(count > 0) { "remote exec ended early" }
                    offset += count
                }
            }
            check(actual.contentEquals(expected)) { "remote exec bytes changed" }
        } finally {
            transport.close()
        }
    }
}
