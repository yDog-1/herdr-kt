package jp.ydog.herdr.kt.transport.ssh

import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UserInfo
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeoutException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Observes an untrusted server host key without authenticating or consulting a trust store.
 * The caller must independently approve the returned key before using it as a strict pin.
 *
 * [timeout] covers DNS, TCP connection, key exchange, and delivery. Cancellation and timeout close the socket.
 * DNS may continue after cancellation; at most four probes can occupy workers at once, and further probes fail
 * with [SshTransportException.LimitExceeded]. Connection failures throw [SshTransportException.ConnectionFailed].
 * OpenSSH host certificates are not probed: only raw host-key algorithms are offered.
 *
 * @throws SshOpenTimeoutException if the total deadline expires.
 */
public suspend fun probeSshHostKey(
    host: String,
    port: Int = DEFAULT_SSH_PORT,
    timeout: SshOpenTimeout,
): SshHostKey {
    require(host.isNotBlank() && host.none { it.isWhitespace() || it == '\u0000' }) { "Invalid SSH host" }
    require(port in 1..MAX_PROBE_PORT) { "Invalid SSH port" }
    val budget = SshOpenBudget(timeout)
    val outcome =
        withTimeoutOrNull(budget.capTimeoutMillis(timeout.millis).toLong()) {
            suspendCancellableCoroutine<Result<SshHostKey>> { continuation ->
                val resources = ProbeResources()
                continuation.invokeOnCancellation { resources.close() }
                try {
                    probeWorkers.execute {
                        val result = runCatching { probe(host, port, budget, resources) }
                        resources.close()
                        continuation.resume(result)
                    }
                } catch (_: RejectedExecutionException) {
                    continuation.resume(
                        Result.failure(SshTransportException.LimitExceeded("No SSH host-key probe slot is available")),
                    )
                }
            }
        } ?: throw budget.timeoutFailure()
    budget.checkRemaining()
    return outcome.getOrThrow()
}

private const val MAX_PROBE_PORT = 65535

private val probeWorkers =
    ThreadPoolExecutor(
        0,
        4,
        60,
        TimeUnit.SECONDS,
        SynchronousQueue(),
        { task -> Thread(task, "herdr-ssh-probe").apply { isDaemon = true } },
    )

private class ProbeResources {
    private var closed = false
    private var socket: Socket? = null

    @Synchronized
    fun checkOpen() {
        if (closed) throw IOException("SSH probe cancelled")
    }

    @Synchronized
    fun register(value: Socket) {
        if (closed) {
            value.close()
            throw IOException("SSH probe cancelled")
        }
        socket = value
    }

    @Synchronized
    fun close() {
        closed = true
        runCatching { socket?.close() }
        socket = null
    }
}

private class ObservedKey(
    val key: SshHostKey,
) : JSchException("SSH host key observed")

private class ProbeHostKeys : HostKeyRepository {
    override fun check(
        host: String,
        key: ByteArray,
    ): Int = throw ObservedKey(SshHostKey.fromBlob(key))

    override fun add(
        hostkey: HostKey,
        ui: UserInfo?,
    ): Unit = Unit

    override fun remove(
        host: String?,
        type: String?,
    ): Unit = Unit

    override fun remove(
        host: String?,
        type: String?,
        key: ByteArray?,
    ): Unit = Unit

    override fun getKnownHostsRepositoryID(): String = "herdr-ssh-probe"

    override fun getHostKey(): Array<HostKey> = emptyArray()

    override fun getHostKey(
        host: String?,
        type: String?,
    ): Array<HostKey> = emptyArray()
}

@Suppress("ThrowsCount", "TooGenericExceptionCaught")
private fun probe(
    host: String,
    port: Int,
    budget: SshOpenBudget,
    resources: ProbeResources,
): SshHostKey {
    try {
        resources.checkOpen()
        budget.checkRemaining()
        val addresses = InetAddress.getAllByName(host)
        resources.checkOpen()
        budget.checkRemaining()
        val session = JSch().getSession("herdr-probe", host, port)
        session.hostKeyRepository = ProbeHostKeys()
        session.setConfig("StrictHostKeyChecking", "yes")
        val rawAlgorithms =
            session
                .getConfig("server_host_key")
                .split(',')
                .filterNot { "-cert-" in it }
                .joinToString(",")
        if (rawAlgorithms.isEmpty()) throw IOException("No raw SSH host-key algorithms configured")
        session.setConfig("server_host_key", rawAlgorithms)
        session.setSocketFactory(
            object : SocketFactory {
                override fun createSocket(
                    host: String,
                    port: Int,
                ): Socket {
                    var failure: IOException? = null
                    for (address in addresses) {
                        budget.checkRemaining()
                        val socket = Socket(Proxy.NO_PROXY)
                        resources.register(socket)
                        try {
                            socket.connect(InetSocketAddress(address, port), budget.capTimeoutMillis(Int.MAX_VALUE))
                            return socket
                        } catch (error: IOException) {
                            socket.close()
                            failure = error
                        }
                    }
                    throw IOException("Could not connect to SSH host", failure)
                }

                override fun getInputStream(socket: Socket) = socket.getInputStream()

                override fun getOutputStream(socket: Socket) = socket.getOutputStream()
            },
        )
        try {
            session.connect(budget.capTimeoutMillis(Int.MAX_VALUE))
            throw IOException("SSH host-key verification was not reached")
        } catch (observed: ObservedKey) {
            return observed.key
        } finally {
            session.disconnect()
        }
    } catch (failure: SshOpenTimeoutException) {
        throw failure
    } catch (failure: Exception) {
        throw SshTransportException.ConnectionFailed(failure)
    }
}
