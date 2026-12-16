package jp.ydog.herdr.kt.transport.ssh

import com.jcraft.jsch.JSch
import com.jcraft.jsch.Logger
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val KEY_PATH_MARKER = "synthetic-ssh-key-path"

class SshCredentialLoggingTest {
    @Test
    fun rejectedKeyPathStaysOutOfEnabledJschLogging() {
        val root = Files.createTempDirectory("herdr-ssh-logger-")
        try {
            val fixture = Files.createDirectory(root.resolve(KEY_PATH_MARKER))
            val output = root.resolve("child.log").toFile()
            val child =
                ProcessBuilder(
                    File(System.getProperty("java.home"), "bin/java").absolutePath,
                    "-Duser.home=$root",
                    "-Djava.io.tmpdir=$root",
                    "-cp",
                    System.getProperty("java.class.path"),
                    SshCredentialLoggingChild::class.java.name,
                    fixture.toString(),
                ).directory(root.toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(output)
                    .apply { environment().clear() }
                    .start()
            try {
                assertTrue(child.waitFor(30, SECONDS), "SSH credential logging fixture timed out")
                val log = output.readText()
                assertTrue(KEY_PATH_MARKER !in log, "synthetic key path escaped into enabled JSch diagnostics")
                assertEquals(0, child.exitValue(), "SSH credential logging fixture failed")
                assertTrue("preauth failure" in log, "public-key diagnostics were not captured")
                assertTrue("Connecting to 127.0.0.1" in log, "public endpoint diagnostics were not captured")
            } finally {
                if (child.isAlive) {
                    child.destroyForcibly()
                    check(child.waitFor(5, SECONDS)) { "SSH credential logging fixture did not stop" }
                }
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}

internal object SshCredentialLoggingChild {
    @JvmStatic
    fun main(args: Array<String>) =
        runBlocking {
            val root = Path.of(args.single())
            val env = SshTestEnv(root)
            EmbeddedSshServer
                .start(root.resolve("server"), authorizedKey = env.other.publicKey)
                .use { server ->
                    env.attach(server)
                    JSch.setLogger(
                        object : Logger {
                            override fun isEnabled(level: Int): Boolean = true

                            override fun log(
                                level: Int,
                                message: String,
                            ) = println(message)
                        },
                    )
                    val failure =
                        runCatching { SshExecTransport.open(env.config()).close() }.exceptionOrNull()
                    check(failure is SshTransportException.AuthenticationFailed)
                    check(server.authenticationAttempts > 0 && server.commandStarts == 0)
                    check(KEY_PATH_MARKER !in failure.stackTraceToString())
                }
        }
}
