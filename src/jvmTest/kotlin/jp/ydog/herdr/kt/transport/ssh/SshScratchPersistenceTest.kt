package jp.ydog.herdr.kt.transport.ssh

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import kotlinx.coroutines.runBlocking
import org.apache.sshd.common.config.keys.PublicKeyEntry
import org.apache.sshd.common.config.keys.PublicKeyEntryResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SshScratchPersistenceTest {
    @Test
    fun credentialsDoNotPersistInIsolatedHomeOrTemp() {
        val root = Files.createTempDirectory("herdr-ssh-scratch-")
        try {
            val home = Files.createDirectory(root.resolve("home"))
            val tmp = Files.createDirectory(root.resolve("tmp"))
            val fixture = Files.createDirectory(root.resolve("fixture"))
            val classpath = checkNotNull(System.getProperty("herdr.test.classpath"))
            val outputFile = fixture.resolve("child-output")
            val process =
                ProcessBuilder(
                    File(System.getProperty("java.home"), "bin/java").absolutePath,
                    "-Duser.home=$home",
                    "-Djava.io.tmpdir=$tmp",
                    "-cp",
                    classpath,
                    ScratchCredentialChild::class.java.name,
                    home.toString(),
                    tmp.toString(),
                    fixture.toString(),
                ).redirectErrorStream(true)
                    .redirectOutput(outputFile.toFile())
                    .apply { environment()["HOME"] = home.toString() }
                    .start()
            val completed = process.waitFor(60, TimeUnit.SECONDS)
            if (!completed) {
                process.destroyForcibly()
                process.waitFor()
            }
            assertTrue(completed, "isolated child timed out")
            val output = Files.readString(outputFile)
            val reason =
                when {
                    "ClassNotFoundException" in output -> "child class not found"
                    "NoClassDefFoundError" in output -> "child dependency not found"
                    "synthetic credential persisted in scratch" in output -> "synthetic credential persisted in scratch"
                    else -> "child failed; output suppressed"
                }
            assertEquals(0, process.exitValue(), reason)
            assertTrue(output.contains("scratch credential cases completed"), "child did not complete all cases")
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}

internal object ScratchCredentialChild {
    @JvmStatic
    fun main(args: Array<String>) =
        runBlocking {
            val home = Path.of(args[0])
            val tmp = Path.of(args[1])
            val fixture = Path.of(args[2])
            check(System.getenv("HOME") == home.toString())
            check(System.getProperty("user.home") == home.toString())
            check(System.getProperty("java.io.tmpdir") == tmp.toString())
            val password = "synthetic-password-8395a"
            val passphrase = "synthetic-passphrase-9382b"
            val wrong = "synthetic-wrong-passphrase-7209c"
            val key = KeyPair.genKeyPair(JSch(), KeyPair.RSA, 2048)
            val keyFile = fixture.resolve("encrypted-key")
            Files.newOutputStream(keyFile).use { key.writeOpenSSHv1PrivateKey(it, passphrase.toByteArray()) }
            val publicLine = ByteArrayOutputStream().also { key.writePublicKey(it, "test") }.toString(Charsets.UTF_8)
            val publicKey =
                PublicKeyEntry
                    .parsePublicKeyEntry(publicLine)
                    .resolvePublicKey(null, emptyMap<String, String>(), PublicKeyEntryResolver.IGNORING)
            val keyBytes = Files.readAllBytes(keyFile)
            val keyPayload =
                keyBytes.toString(Charsets.UTF_8).lineSequence().first { !it.startsWith("-----") && it.isNotBlank() }
            val markers =
                listOf(
                    password.toByteArray(),
                    passphrase.toByteArray(),
                    wrong.toByteArray(),
                    keyBytes,
                    keyPayload.toByteArray(),
                )
            val roots = listOf(home, tmp)
            positiveControls(roots, markers)
            check(!containsMarker(roots, markers)) { "scratch was not clean before authentication" }
            val server =
                EmbeddedSshServer
                    .start(
                        fixture.resolve("server"),
                        authorizedKey = publicKey,
                        password = "server-only-password",
                        immediateOutput = byteArrayOf(42),
                    )
            try {
                exerciseCredentials(server, keyFile, password, passphrase, wrong)
            } finally {
                server.close()
                key.dispose()
            }
            if (System.getenv("HERDR_TEST_INJECT_SCRATCH_LEAK") == "1") {
                Files.write(tmp.resolve("injected"), markers.first())
            }
            check(!containsMarker(roots, markers)) { "synthetic credential persisted in scratch" }
            println("scratch credential cases completed")
        }

    private suspend fun exerciseCredentials(
        server: EmbeddedSshServer,
        keyFile: Path,
        password: String,
        passphrase: String,
        wrong: String,
    ) {
        val store = InMemorySshHostKeyStore().apply { record("127.0.0.1", server.port, server.hostKey) }

        fun config(credentials: SshCredentials) =
            SshExecConfig(
                host = "127.0.0.1",
                user = "tester",
                port = server.port,
                credentials = credentials,
                hostKeys = SshHostKeyVerification(store),
            )
        val rejectedPassword =
            runCatching {
                SshExecTransport.open(config(SshCredentials.Password { password.toCharArray() }))
            }.exceptionOrNull()
        check(rejectedPassword is SshTransportException.AuthenticationFailed)
        check(server.authenticationAttempts > 0)
        val transport =
            SshExecTransport.open(config(SshCredentials.KeyFiles(listOf(keyFile)) { passphrase.toByteArray() }))
        try {
            val data = ByteArray(1)
            check(transport.read(data) == 1 && data[0] == 42.toByte())
        } finally {
            transport.close()
        }
        val rejectedKey =
            runCatching {
                SshExecTransport.open(config(SshCredentials.KeyFiles(listOf(keyFile)) { wrong.toByteArray() }))
            }.exceptionOrNull()
        check(rejectedKey is SshTransportException.AuthenticationFailed)
    }

    private fun positiveControls(
        roots: List<Path>,
        markers: List<ByteArray>,
    ) {
        for (root in roots) {
            val probe = root.resolve("positive-control")
            for (marker in markers) {
                Files.write(probe, marker)
                check(containsMarker(roots, listOf(marker))) { "positive control was not detected" }
            }
            Files.delete(probe)
        }
    }

    private fun containsMarker(
        roots: List<Path>,
        markers: List<ByteArray>,
    ): Boolean =
        roots.any { root ->
            Files.walk(root).use { paths ->
                paths.filter { Files.isRegularFile(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) }.anyMatch { path ->
                    val bytes = Files.readAllBytes(path)
                    markers.any { marker ->
                        (0..bytes.size - marker.size).any { start ->
                            marker.indices.all { bytes[start + it] == marker[it] }
                        }
                    }
                }
            }
        }
}
