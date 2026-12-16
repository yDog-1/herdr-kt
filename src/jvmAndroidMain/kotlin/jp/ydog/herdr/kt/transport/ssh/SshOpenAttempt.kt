package jp.ydog.herdr.kt.transport.ssh

import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal class SshOpenBudget(
    private val timeout: SshOpenTimeout,
) {
    private val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout.millis.toLong())

    fun remainingNanos(): Long = deadline - System.nanoTime()

    fun timeoutFailure(): SshOpenTimeoutException = SshOpenTimeoutException(timeout)

    fun checkRemaining() {
        if (remainingNanos() <= 0) throw timeoutFailure()
    }

    fun capTimeoutMillis(configured: Int): Int {
        val remaining = remainingNanos()
        if (remaining <= 0) throw timeoutFailure()
        // Round up: zero is an infinite timeout in Socket.connect and JSch.
        return minOf(configured.toLong(), TimeUnit.NANOSECONDS.toMillis(remaining - 1) + 1).toInt()
    }
}

internal class ResolvedSshRoute(
    val addresses: List<InetAddress>,
    val budget: SshOpenBudget,
)

internal interface ResolvedOpenControl {
    fun checkOpening()

    fun registerSocket(socket: Socket)

    fun forgetSocket(socket: Socket): Boolean
}

internal class SshOpenAttempt(
    private val route: ResolvedSshRoute?,
    private val control: ResolvedOpenControl?,
    private val legacyActive: () -> Boolean = { true },
) {
    private val session = AtomicReference<Session?>()

    fun checkOpening() {
        if (control == null) {
            if (!legacyActive()) throw CancellationException("SSH open no longer has a caller")
        } else {
            control.checkOpening()
        }
    }

    fun registerSession(value: Session) {
        session.set(value)
        checkOpening()
    }

    fun disconnect() {
        runCatching { session.get()?.disconnect() }
    }

    fun timeoutMillis(configured: Int): Int {
        checkOpening()
        return route?.budget?.capTimeoutMillis(configured) ?: configured
    }

    fun socketFactory(configuredTimeout: Int): SocketFactory? =
        route?.let {
            object : SocketFactory {
                override fun createSocket(
                    host: String,
                    port: Int,
                ): Socket = dial(it.addresses, port, configuredTimeout, checkNotNull(control))

                override fun getInputStream(socket: Socket) = socket.getInputStream()

                override fun getOutputStream(socket: Socket) = socket.getOutputStream()
            }
        }

    private fun dial(
        addresses: List<InetAddress>,
        port: Int,
        configuredTimeout: Int,
        control: ResolvedOpenControl,
    ): Socket {
        var lastFailure: IOException? = null
        for (address in addresses) {
            val candidate = Socket(Proxy.NO_PROXY)
            var registered = false
            var connected = false
            try {
                control.registerSocket(candidate)
                registered = true
                candidate.connect(InetSocketAddress(address, port), timeoutMillis(configuredTimeout))
                connected = true
                return candidate
            } catch (failure: IOException) {
                lastFailure = failure
            } finally {
                if (!connected && (!registered || control.forgetSocket(candidate))) runCatching { candidate.close() }
            }
        }
        checkOpening()
        throw IOException("Could not connect to a resolved SSH address", lastFailure)
    }
}

internal suspend fun awaitLegacySshOpen(start: (SshOpenAttempt) -> SshExecTransport): SshExecTransport =
    suspendCancellableCoroutine { continuation ->
        val attempt = SshOpenAttempt(null, null) { continuation.isActive }
        continuation.invokeOnCancellation { attempt.disconnect() }
        daemonThread("herdr-ssh-connect") {
            runCatching { start(attempt) }.fold(
                { transport -> continuation.resume(transport) { _, undelivered, _ -> undelivered.close() } },
                { failure ->
                    attempt.disconnect()
                    continuation.resumeWith(Result.failure(failure))
                },
            )
        }.start()
    }

internal fun daemonThread(
    name: String,
    action: () -> Unit,
): Thread = Thread(action, name).apply { isDaemon = true }
