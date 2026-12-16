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
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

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

internal class SshOpenAttempt(
    private val route: ResolvedSshRoute?,
) {
    private val owner = AtomicReference<Ownership>(Ownership.Opening)
    private val session = AtomicReference<Session?>()
    private val socket = AtomicReference<Socket?>()

    private sealed interface Ownership {
        data object Opening : Ownership

        class Ready(
            val transport: SshExecTransport,
        ) : Ownership

        data object HandedOff : Ownership

        data object Abandoned : Ownership
    }

    fun publish(opened: SshExecTransport): Boolean = owner.compareAndSet(Ownership.Opening, Ownership.Ready(opened))

    fun handOff(): Boolean {
        val ready = owner.get()
        if (ready !is Ownership.Ready || !owner.compareAndSet(ready, Ownership.HandedOff)) return false
        val onTime = route == null || route.budget.remainingNanos() > 0
        if (!onTime) {
            sshOpenCleanup.execute {
                closeSocket()
                ready.transport.close()
            }
        }
        return onTime
    }

    fun fail(): Boolean = owner.compareAndSet(Ownership.Opening, Ownership.Abandoned)

    fun stop(deliverTimeout: (() -> Unit)? = null) {
        val previous =
            owner.getAndUpdate {
                when (it) {
                    Ownership.Opening, is Ownership.Ready -> Ownership.Abandoned
                    Ownership.HandedOff, Ownership.Abandoned -> it
                }
            }
        if (previous == Ownership.HandedOff || previous == Ownership.Abandoned) return

        val cleanup: () -> Unit = {
            if (previous == Ownership.Opening && route == null) {
                cleanUpFailure()
            } else {
                closeSocket()
                (previous as? Ownership.Ready)?.transport?.close()
            }
        }
        if (deliverTimeout == null) {
            cleanup()
        } else {
            // Ready already has a worker-selected result; handOff rejects it after a stop.
            if (previous == Ownership.Opening) sshTimeoutDelivery.execute(deliverTimeout)
            sshOpenCleanup.execute(cleanup)
        }
    }

    private fun closeSocket() {
        // This also closes sockets that JSch has not yet attached to a connected session.
        runCatching { socket.get()?.close() }
    }

    fun cleanUpFailure() {
        closeSocket()
        runCatching { session.get()?.disconnect() }
    }

    fun checkOpening() {
        route?.budget?.checkRemaining()
        if (owner.get() != Ownership.Opening) throw CancellationException("SSH open no longer has a caller")
    }

    fun registerSession(value: Session) {
        session.set(value)
        checkOpening()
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
                ): Socket = dial(it.addresses, port, configuredTimeout)

                override fun getInputStream(socket: Socket) = socket.getInputStream()

                override fun getOutputStream(socket: Socket) = socket.getOutputStream()
            }
        }

    private fun dial(
        addresses: List<InetAddress>,
        port: Int,
        configuredTimeout: Int,
    ): Socket {
        var lastFailure: IOException? = null
        for (address in addresses) {
            checkOpening()
            val candidate = Socket(Proxy.NO_PROXY)
            socket.set(candidate)
            var connected = false
            try {
                candidate.connect(InetSocketAddress(address, port), timeoutMillis(configuredTimeout))
                connected = true
                return candidate
            } catch (failure: IOException) {
                lastFailure = failure
            } finally {
                if (!connected) runCatching { candidate.close() }
            }
        }
        checkOpening()
        throw IOException("Could not connect to a resolved SSH address", lastFailure)
    }
}

internal suspend fun awaitSshOpen(
    route: ResolvedSshRoute?,
    start: (SshOpenAttempt) -> SshExecTransport,
): SshExecTransport {
    val budget = route?.budget
    budget?.checkRemaining()
    val attempt = SshOpenAttempt(route)
    var timer: ScheduledFuture<*>? = null
    try {
        val transport =
            suspendCancellableCoroutine { continuation ->
                timer =
                    budget?.let {
                        sshOpenTimer.schedule(
                            {
                                attempt.stop { continuation.resumeWith(Result.failure(it.timeoutFailure())) }
                            },
                            it.remainingNanos(),
                            TimeUnit.NANOSECONDS,
                        )
                    }
                continuation.invokeOnCancellation { attempt.stop() }
                Thread(
                    {
                        runCatching { start(attempt) }.fold(
                            { opened ->
                                if (attempt.publish(opened)) continuation.resume(opened) else opened.close()
                            },
                            { failure ->
                                attempt.cleanUpFailure()
                                if (attempt.fail()) {
                                    val timeout = budget?.takeIf { it.remainingNanos() <= 0 }?.timeoutFailure()
                                    continuation.resumeWith(Result.failure(timeout ?: failure))
                                }
                            },
                        )
                    },
                    "herdr-ssh-connect",
                ).apply {
                    isDaemon = true
                    start()
                }
            }
        if (!attempt.handOff()) {
            budget?.checkRemaining()
            throw CancellationException("SSH open no longer has a caller")
        }
        return transport
    } finally {
        timer?.cancel(false)
    }
}

private val sshTimeoutDelivery = newDeadlineExecutor("delivery")
private val sshOpenCleanup = newDeadlineExecutor("cleanup")

// Neither undispatched caller code nor JSch shutdown may occupy the timer or queue behind another open.
private fun newDeadlineExecutor(role: String) =
    Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "herdr-ssh-open-$role").apply { isDaemon = true }
    }

private val sshOpenTimer =
    ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "herdr-ssh-open-deadline").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
