package jp.ydog.herdr.kt.transport.ssh

import com.jcraft.jsch.Channel
import com.jcraft.jsch.Session
import jp.ydog.herdr.kt.transport.BlockingIoFailure
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.OperationGate
import jp.ydog.herdr.kt.transport.awaitBlockingIo
import jp.ydog.herdr.kt.transport.checkByteRange
import jp.ydog.herdr.kt.transport.newTransportExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.io.OutputStream

internal class SshByteStream(
    private val config: SshExecConfig,
    private val session: Session,
    private val channel: Channel,
    private val input: InputStream,
    private val output: OutputStream,
    private val beforeDisconnect: () -> Unit = {},
    private val closeOutput: Boolean = true,
    private val checkWorkerBeforeWrite: Boolean = false,
    private val closeExtra: () -> Unit = {},
) : ByteStreamTransport {
    private val lifecycleLock = Any()
    private val readCopyLock = Any()
    private val readExecutor = newTransportExecutor("ssh-read")
    private val writeExecutor = newTransportExecutor("ssh-write")
    private val readGate = OperationGate(config.maxPendingReads)
    private val writeGate = OperationGate(config.maxPendingWrites)

    @Volatile private var closed = false

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        checkByteRange(destination.size, offset, length)
        if (length == 0) return 0
        if (!readGate.tryAcquire()) throw SshTransportException.LimitExceeded("Too many pending read operations")
        try {
            if (closed) throw SshTransportException.SessionClosed("SSH transport is closed")
            val (count, bytes) =
                awaitBlockingIo(
                    readExecutor,
                    onFailure = ::streamFailure,
                    onCancellation = ::closeQuietly,
                    cancellationBarrier = readCopyLock,
                ) {
                    val buffer = ByteArray(minOf(length, config.maxReadBytes))
                    input.read(buffer) to buffer
                }
            if (count > 0) {
                val context = currentCoroutineContext()
                synchronized(readCopyLock) {
                    context.ensureActive()
                    bytes.copyInto(destination, offset, 0, count)
                }
            }
            return count
        } finally {
            readGate.release()
        }
    }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        checkByteRange(source.size, offset, length)
        if (length == 0) return 0
        if (!writeGate.tryAcquire()) throw SshTransportException.LimitExceeded("Too many pending write operations")
        try {
            checkWritable()
            val accepted = minOf(length, config.maxWriteBytes)
            val copy = source.copyOfRange(offset, offset + accepted)
            return awaitBlockingIo(writeExecutor, onFailure = ::streamFailure, onCancellation = ::closeQuietly) {
                checkWorkerWritable()
                output.write(copy)
                output.flush()
                // The peer may already have replied and closed. Do not turn a completed flush into an error.
                accepted
            }
        } finally {
            writeGate.release()
        }
    }

    override fun close() {
        synchronized(lifecycleLock) {
            closed = true
            runCatching { beforeDisconnect() }
            runCatching { channel.disconnect() }
            runCatching { session.disconnect() }
            runCatching { input.close() }
            if (closeOutput) runCatching { output.close() }
            closeExtra()
            readExecutor.shutdown()
            writeExecutor.shutdown()
        }
    }

    private fun checkWritable() {
        if (closed || channel.isClosed) throw SshTransportException.SessionClosed("SSH session is closed")
    }

    private fun checkWorkerWritable() {
        if (checkWorkerBeforeWrite && (closed || channel.isClosed)) throw java.io.IOException("SSH session is closed")
    }

    private fun closeQuietly() {
        runCatching { close() }
    }

    private fun streamFailure(kind: BlockingIoFailure): SshTransportException =
        SshTransportException.SessionClosed(
            when (kind) {
                BlockingIoFailure.IO, BlockingIoFailure.FAILED -> "SSH stream I/O failed"
                BlockingIoFailure.INTERRUPTED -> "SSH stream operation interrupted"
                BlockingIoFailure.UNAVAILABLE -> "SSH transport is closed"
            },
        )
}
