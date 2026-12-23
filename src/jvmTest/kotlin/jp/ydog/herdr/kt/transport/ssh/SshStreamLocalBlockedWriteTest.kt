package jp.ydog.herdr.kt.transport.ssh

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout
import jp.ydog.herdr.kt.transport.ssh.resolved.openResolvedSshStreamLocal
import jp.ydog.herdr.kt.transport.writeFully
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetAddress
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Path
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SshStreamLocalBlockedWriteTest {
    @Test
    fun cancellationReleasesBlockedWriter() = blockedWrite(cancel = true)

    @Test
    fun repeatedCloseReleasesBlockedWriter() = blockedWrite(cancel = false)

    private fun blockedWrite(cancel: Boolean) {
        StreamLocalSshd.start().use { server ->
            val path = server.root.resolve("blocked.sock")
            ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { listener ->
                listener.bind(UnixDomainSocketAddress.of(path))
                val existing = Thread.getAllStackTraces().keys
                val transport = open(server, path)
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    accept(listener).use { peer ->
                        confirmConnection(transport, peer)
                        val progress = AtomicLong()
                        val writer =
                            scope.async {
                                val data = ByteArray(CHUNK_BYTES)
                                while (true) {
                                    transport.writeFully(data)
                                    progress.addAndGet(data.size.toLong())
                                }
                            }
                        val worker = awaitBlockedWriter(existing, progress, writer)
                        shutdown(transport, writer, cancel)
                        awaitCondition("SSH write worker survived shutdown") { !worker.isAlive }
                    }
                } finally {
                    // On a regression, let listener/server teardown unblock both daemon tasks.
                    daemonTask { transport.close() }
                    daemonTask { scope.cancel() }
                }
            }
            server.awaitNoSessions()
        }
    }

    private fun open(
        server: StreamLocalSshd,
        path: Path,
    ): ByteStreamTransport =
        runBlocking {
            openResolvedSshStreamLocal(
                SshStreamLocalConfig(
                    host = server.host,
                    user = server.user,
                    credentials = SshCredentials.KeyFiles(listOf(server.clientKey)),
                    hostKeys = server.trusted(),
                    socketPath = path.toString(),
                    port = server.port,
                ),
                listOf(InetAddress.getByName("127.0.0.1")),
                SshOpenTimeout(10_000),
            )
        }

    private fun accept(listener: ServerSocketChannel): SocketChannel {
        listener.configureBlocking(false)
        var accepted: SocketChannel? = null
        awaitCondition("sshd did not connect to Unix listener") {
            accepted = listener.accept()
            accepted != null
        }
        return checkNotNull(accepted)
    }

    private fun confirmConnection(
        transport: ByteStreamTransport,
        peer: SocketChannel,
    ) {
        peer.configureBlocking(false)
        daemonTask { runBlocking { transport.writeFully(byteArrayOf(42)) } }.get(10, TimeUnit.SECONDS)
        val greeting = ByteBuffer.allocate(1)
        awaitCondition("greeting did not reach Unix peer") { peer.read(greeting) == 1 }
        assertEquals(42.toByte(), greeting.array()[0])
    }

    private fun awaitBlockedWriter(
        existing: Set<Thread>,
        progress: AtomicLong,
        writer: Deferred<Unit>,
    ): Thread {
        var worker: Thread? = null
        var lastProgress = -1L
        var stableSince = System.nanoTime()
        awaitCondition("writer did not remain blocked in JSch after exceeding the SSH window") {
            val threads = Thread.getAllStackTraces()
            val candidate = threads.keys.firstOrNull { it !in existing && it.name == "herdr-ssh-write" }
            val waiting =
                candidate != null && candidate.state in BLOCKED_STATES &&
                    threads.getValue(candidate).any {
                        it.className == "com.jcraft.jsch.Session" && it.methodName == "write"
                    }
            val current = progress.get()
            if (current != lastProgress || !waiting || writer.isCompleted) {
                lastProgress = current
                stableSince = System.nanoTime()
            }
            (
                current >= 2L * CHUNK_BYTES && waiting && !writer.isCompleted &&
                    System.nanoTime() - stableSince >= TimeUnit.MILLISECONDS.toNanos(500)
            ).also { blocked ->
                if (blocked) worker = candidate
            }
        }
        return checkNotNull(worker)
    }

    private fun shutdown(
        transport: ByteStreamTransport,
        writer: Deferred<Unit>,
        cancel: Boolean,
    ) {
        daemonTask {
            if (cancel) runBlocking { writer.cancelAndJoin() }
            transport.close()
            transport.close()
        }.get(10, TimeUnit.SECONDS)
        if (!cancel) {
            assertFailsWith<SshTransportException.SessionClosed> {
                runBlocking { withTimeout(10_000) { writer.await() } }
            }
        }
    }

    private fun daemonTask(block: () -> Unit): FutureTask<Unit> =
        FutureTask(block).also { Thread(it, "blocked-write-test").apply { isDaemon = true }.start() }

    private fun awaitCondition(
        message: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (!condition()) {
            check(System.nanoTime() < deadline) { message }
            Thread.sleep(25)
        }
    }

    private companion object {
        const val CHUNK_BYTES = 1024 * 1024
        val BLOCKED_STATES = setOf(Thread.State.WAITING, Thread.State.TIMED_WAITING, Thread.State.BLOCKED)
    }
}
