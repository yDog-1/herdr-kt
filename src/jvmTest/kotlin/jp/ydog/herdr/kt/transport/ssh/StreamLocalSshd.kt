package jp.ydog.herdr.kt.transport.ssh

import org.junit.Assume.assumeTrue
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Dedicated loopback sshd with generated keys, independent of Core or the user's SSH configuration. */
internal class StreamLocalSshd private constructor(
    val root: Path,
    val port: Int,
    val hostKey: SshHostKey,
    val clientKey: Path,
    val unauthorizedKey: Path,
    private val process: Process,
) : AutoCloseable {
    val user: String = System.getProperty("user.name")
    val host: String = "streamlocal.invalid"
    val log: String get() = Files.readString(root.resolve("sshd.log"))

    fun trusted(): SshHostKeyVerification {
        val store = InMemorySshHostKeyStore().also { it.record(host, port, hostKey) }
        return SshHostKeyVerification(store)
    }

    fun awaitNoSessions() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (process.descendants().anyMatch { it.isAlive }) {
            check(System.nanoTime() < deadline) { "sshd session survived cleanup:\n$log" }
            Thread.sleep(25)
        }
    }

    override fun close() {
        process.descendants().forEach { it.destroyForcibly() }
        process.destroy()
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            check(process.waitFor(5, TimeUnit.SECONDS)) { "sshd survived cleanup" }
        }
        check(root.toFile().deleteRecursively()) { "could not delete $root" }
    }

    companion object {
        fun start(allowForwarding: Boolean = true): StreamLocalSshd {
            val optIn = System.getenv("HERDR_SSH_STREAMLOCAL_E2E")
            assumeTrue("Set HERDR_SSH_STREAMLOCAL_E2E=true to run OpenSSH streamlocal tests", optIn != null)
            check(optIn == "true") { "HERDR_SSH_STREAMLOCAL_E2E must be true when set" }
            val sshd = checkNotNull(SshE2eSetup.findOnPath("sshd")) { "sshd is required" }
            val keygen = checkNotNull(SshE2eSetup.findOnPath("ssh-keygen")) { "ssh-keygen is required" }
            val root = Files.createTempDirectory(Paths.get("/tmp"), "hsl-")
            var process: Process? = null
            try {
                Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx------"))
                generateKeys(keygen, root)
                val fields = Files.readString(root.resolve("host.pub")).trim().split(" ")
                val hostKey = SshHostKey.fromBlob(Base64.getDecoder().decode(fields[1]))
                val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
                val config = root.resolve("sshd_config")
                Files.writeString(
                    config,
                    """
                    Port $port
                    ListenAddress 127.0.0.1
                    HostKey ${root.resolve("host")}
                    PidFile ${root.resolve("sshd.pid")}
                    AuthorizedKeysFile ${root.resolve("authorized_keys")}
                    StrictModes no
                    UsePAM no
                    PasswordAuthentication no
                    KbdInteractiveAuthentication no
                    PubkeyAuthentication yes
                    AuthenticationMethods publickey
                    AllowStreamLocalForwarding ${if (allowForwarding) "local" else "no"}
                    MaxSessions 0
                    LogLevel VERBOSE
                    """.trimIndent() + "\n",
                )
                val syntax = runCommand(listOf(sshd.toString(), "-t", "-f", config.toString()))
                check(syntax.exitCode == 0) { "sshd rejected config: ${syntax.stderr}" }
                val log = root.resolve("sshd.log")
                process =
                    ProcessBuilder(sshd.toString(), "-D", "-e", "-f", config.toString())
                        .redirectErrorStream(true)
                        .redirectOutput(log.toFile())
                        .start()
                awaitListening(process, port, log)
                return StreamLocalSshd(
                    root,
                    port,
                    hostKey,
                    root.resolve("client"),
                    root.resolve("unauthorized"),
                    process,
                )
            } catch (failure: Throwable) {
                process?.destroyForcibly()
                process?.waitFor(5, TimeUnit.SECONDS)
                root.toFile().deleteRecursively()
                throw failure
            }
        }

        private fun generateKeys(
            keygen: Path,
            root: Path,
        ) {
            for (name in listOf("host", "client", "unauthorized")) {
                val command =
                    listOf(keygen.toString(), "-q", "-t", "ed25519", "-N", "", "-f", root.resolve(name).toString())
                val result = runCommand(command)
                check(result.exitCode == 0) { "ssh-keygen failed: ${result.stderr}" }
            }
            Files.writeString(
                root.resolve("authorized_keys"),
                "restrict,port-forwarding " + Files.readString(root.resolve("client.pub")),
            )
        }

        private fun awaitListening(
            process: Process,
            port: Int,
            log: Path,
        ) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            while (true) {
                check(process.isAlive) { "sshd exited: ${Files.readString(log)}" }
                val listening =
                    runCatching {
                        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 200) }
                    }.isSuccess
                if (listening) return
                check(System.nanoTime() < deadline) { "sshd did not listen: ${Files.readString(log)}" }
                Thread.sleep(25)
            }
        }
    }
}
