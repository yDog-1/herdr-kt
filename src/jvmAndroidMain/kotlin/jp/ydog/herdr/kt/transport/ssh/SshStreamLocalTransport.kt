package jp.ydog.herdr.kt.transport.ssh

import com.jcraft.jsch.ChannelDirectStreamLocal
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeoutException
import kotlinx.coroutines.CancellationException
import java.io.Closeable
import java.io.IOException

internal object SshStreamLocalTransport {
    // JSch can throw unchecked exceptions while constructing or opening the channel.
    @Suppress("TooGenericExceptionCaught")
    fun start(
        config: SshStreamLocalConfig,
        session: Session,
        attempt: SshOpenAttempt,
    ): ByteStreamTransport {
        val streams = mutableListOf<Closeable>()
        var channel: ChannelDirectStreamLocal? = null
        var started = false
        try {
            val direct =
                (session.openChannel("direct-streamlocal@openssh.com") as ChannelDirectStreamLocal)
                    .also { channel = it }
            direct.socketPath = config.socketPath
            direct.setOrgIPAddress("")
            direct.setOrgPort(0)
            direct.setInputStream(null)
            val input = direct.inputStream.also(streams::add)
            val output = direct.outputStream.also(streams::add)
            direct.connect(attempt.timeoutMillis(config.connectTimeoutMillis))
            attempt.checkOpening()
            if (!direct.isConnected && !direct.isClosed) throw SshTransportException.ConnectionFailed(null)
            val socket = attempt.connectedSocket()
            return SshByteStream(
                config.connectionConfig,
                session,
                direct,
                input,
                output,
                beforeDisconnect = { socket.close() },
                closeOutput = false,
                checkWorkerBeforeWrite = true,
            ).also { started = true }
        } catch (failure: JSchException) {
            failOpen(failure)
        } catch (failure: IOException) {
            failOpen(failure)
        } catch (failure: RuntimeException) {
            failOpen(failure)
        } finally {
            if (!started) {
                runCatching { channel?.disconnect() }
                streams.forEach { runCatching { it.close() } }
            }
        }
    }

    private fun failOpen(failure: Exception): Nothing =
        throw when (failure) {
            is SshOpenTimeoutException,
            is CancellationException,
            is SshTransportException.ConnectionFailed,
            -> failure

            else -> SshTransportException.ConnectionFailed(null)
        }
}
