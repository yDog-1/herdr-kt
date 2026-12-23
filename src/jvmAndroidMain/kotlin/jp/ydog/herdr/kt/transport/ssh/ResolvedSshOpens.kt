package jp.ydog.herdr.kt.transport.ssh

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.Socket
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.resume

internal const val MAX_RESOLVED_SSH_OPENS = 4
internal val resolvedSshOpens: ResolvedSshOpens by lazy { ResolvedSshOpens(MAX_RESOLVED_SSH_OPENS) }

/** Each live ticket reserves three workers until all effects and the waiter settle. */
internal class ResolvedSshOpens(
    capacity: Int,
) : AutoCloseable {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val slots = List(capacity) { Slot() }
    private var closed = false

    init {
        require(capacity > 0)
        val workers =
            slots.flatMap { slot ->
                Lane.entries.map { lane -> daemonThread("herdr-ssh-${lane.name.lowercase()}") { work(slot, lane) } }
            }
        var started = false
        try {
            workers.forEach(Thread::start)
            daemonThread("herdr-ssh-open-clock", ::clock).start()
            started = true
        } finally {
            if (!started) close()
        }
    }

    private enum class Lane { SETUP, DELIVER, ABORT }

    private class Slot {
        var ticket: Ticket? = null
    }

    private sealed interface Outcome {
        data object Opening : Outcome

        class Ready(
            val transport: ByteStreamTransport,
        ) : Outcome

        class Failed(
            val failure: Throwable,
        ) : Outcome

        data object Transferred : Outcome
    }

    private class Abort(
        private val socket: Socket?,
        private val transport: ByteStreamTransport?,
        private val readers: List<Thread>,
        private val awaitSetup: () -> Unit,
    ) {
        fun close() {
            runCatching { socket?.close() }
            runCatching { transport?.close() }
            if (readers.isNotEmpty()) {
                // A registered reader may not have reached Thread.start() yet.
                awaitSetup()
                readers.forEach(::joinReader)
            }
        }

        private fun joinReader(reader: Thread) {
            while (reader.isAlive) {
                try {
                    reader.join()
                } catch (_: InterruptedException) {
                    continue
                }
            }
        }
    }

    suspend fun open(
        route: ResolvedSshRoute,
        start: (SshOpenAttempt) -> SshExecTransport,
    ): SshExecTransport = openStream(route, start) as SshExecTransport

    suspend fun openStream(
        route: ResolvedSshRoute,
        start: (SshOpenAttempt) -> ByteStreamTransport,
    ): ByteStreamTransport {
        val context = currentCoroutineContext()
        context.ensureActive()
        route.budget.checkRemaining()
        val watcher = Job(context[Job])
        var ticket: Ticket? = null
        try {
            suspendCancellableCoroutine { continuation ->
                val admitted = admit(route, watcher, continuation, start)
                ticket = admitted
                watcher.invokeOnCompletion { if (it != null) admitted.cancel() }
                continuation.invokeOnCancellation { admitted.cancel() }
            }
            return checkNotNull(ticket).claim()
        } finally {
            ticket?.cancel(exiting = true)
            watcher.complete()
        }
    }

    private fun admit(
        route: ResolvedSshRoute,
        watcher: Job,
        continuation: CancellableContinuation<Unit>,
        start: (SshOpenAttempt) -> ByteStreamTransport,
    ): Ticket =
        lock.withLock {
            val slot =
                slots.firstOrNull { !closed && it.ticket == null }
                    ?: throw SshTransportException.LimitExceeded("No resolved SSH open slot is available")
            route.budget.checkRemaining()
            Ticket(slot, route, watcher, continuation, start).also {
                slot.ticket = it
                changed.signalAll()
            }
        }

    override fun close() {
        lock.withLock {
            closed = true
            changed.signalAll()
        }
    }

    private fun work(
        slot: Slot,
        lane: Lane,
    ) {
        while (true) {
            val action =
                lock.withLock {
                    var pending = slot.ticket?.take(lane)
                    while (pending == null) {
                        if (closed && slot.ticket == null) return
                        changed.awaitUninterruptibly()
                        pending = slot.ticket?.take(lane)
                    }
                    pending
                }
            // A callback can leave its worker interrupted; don't pass that state to a later open.
            Thread.interrupted()
            action.invoke()
        }
    }

    private fun clock() {
        lock.withLock {
            while (!closed || slots.any { it.ticket != null }) {
                val remaining = slots.mapNotNull { it.ticket?.expireOrMeasure() }.minOrNull()
                if (remaining == null) changed.awaitUninterruptibly() else changed.awaitNanos(remaining)
            }
        }
    }

    // Ticket identity is its generation. All state and mailboxes use the owner's lock.
    private inner class Ticket(
        private val slot: Slot,
        private val route: ResolvedSshRoute,
        private val watcher: Job,
        private val waiter: CancellableContinuation<Unit>,
        private val start: (SshOpenAttempt) -> ByteStreamTransport,
    ) : ResolvedOpenControl {
        private var outcome: Outcome = Outcome.Opening
        private var socket: Socket? = null
        private var abort: Abort? = null
        private val readers = mutableListOf<Thread>()
        private val started = mutableSetOf<Lane>()
        private val settled = mutableSetOf<Lane>()
        private var exited = false

        @Suppress("TooGenericExceptionCaught")
        private val deliver: () -> Unit = {
            try {
                waiter.resume(Unit)
            } catch (_: Throwable) {
                lock.withLock { stop(SshTransportException.ConnectionFailed(cause = null)) }
            }
        }

        fun take(lane: Lane): (() -> Unit)? {
            val action =
                when (lane) {
                    Lane.SETUP -> ::setup
                    Lane.DELIVER -> if (outcome == Outcome.Opening) null else deliver
                    Lane.ABORT -> abort?.let { it::close }
                }
            if (action == null || lane in started) return null
            started += lane
            return {
                // Settlement accounts for the lane invocation, not for the caller acknowledging delivery.
                action()
                lock.withLock {
                    settled += lane
                    retire()
                    changed.signalAll()
                }
            }
        }

        fun expireOrMeasure(): Long? {
            if (!canStop) return null
            val remaining = route.budget.remainingNanos()
            return if (remaining > 0) {
                remaining
            } else {
                stop(route.budget.timeoutFailure())
                null
            }
        }

        fun cancel(exiting: Boolean = false) =
            lock.withLock {
                if (exiting) exited = true
                stop(CancellationException("SSH open no longer has a caller"))
                retire()
            }

        fun claim(): ByteStreamTransport =
            lock.withLock {
                watcher.ensureActive()
                expireOrMeasure()
                when (val result = outcome) {
                    is Outcome.Ready -> {
                        outcome = Outcome.Transferred
                        socket = null
                        readers.clear()
                        changed.signalAll()
                        result.transport
                    }

                    is Outcome.Failed -> {
                        throw result.failure
                    }

                    else -> {
                        error("SSH open woke without an outcome")
                    }
                }
            }

        override fun checkOpening() =
            lock.withLock {
                watcher.ensureActive()
                route.budget.checkRemaining()
                if (outcome != Outcome.Opening) throw CancellationException("SSH open is no longer pending")
            }

        override fun registerSocket(socket: Socket) =
            lock.withLock {
                checkOpening()
                this.socket = socket
            }

        override fun forgetSocket(socket: Socket): Boolean =
            lock.withLock {
                if (this.socket !== socket) return false
                this.socket = null
                true
            }

        override fun registerReader(thread: Thread) {
            lock.withLock {
                checkOpening()
                readers += thread
            }
        }

        private fun setup() {
            val attempt = SshOpenAttempt(route, this)
            val result = runCatching { start(attempt) }
            result.onFailure { attempt.disconnect() }
            val undelivered =
                lock.withLock {
                    expireOrMeasure()
                    val unclaimed = if (outcome != Outcome.Opening) result.getOrNull() else null
                    if (outcome == Outcome.Opening) {
                        result.fold(
                            { outcome = Outcome.Ready(it) },
                            { stop(it) },
                        )
                        changed.signalAll()
                    }
                    unclaimed
                }
            runCatching { undelivered?.close() }
        }

        private val canStop: Boolean get() = outcome == Outcome.Opening || outcome is Outcome.Ready

        private fun stop(failure: Throwable) {
            if (!canStop) return
            val transport = (outcome as? Outcome.Ready)?.transport
            if (socket != null || transport != null || readers.isNotEmpty()) {
                abort =
                    Abort(socket, transport, readers.toList()) {
                        lock.withLock {
                            while (Lane.SETUP !in settled) changed.awaitUninterruptibly()
                        }
                    }
            }
            socket = null
            readers.clear()
            outcome = Outcome.Failed(failure)
            changed.signalAll()
        }

        private fun retire() {
            val setupAndDeliveryDone = Lane.SETUP in settled && Lane.DELIVER in settled
            val abortDone = abort == null || Lane.ABORT in settled
            if (exited && setupAndDeliveryDone && abortDone) {
                if (slot.ticket === this) slot.ticket = null
                changed.signalAll()
            }
        }
    }
}
