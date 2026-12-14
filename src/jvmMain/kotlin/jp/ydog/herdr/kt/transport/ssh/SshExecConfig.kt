package jp.ydog.herdr.kt.transport.ssh

import jp.ydog.herdr.kt.transport.LocalProcessConfig
import java.io.IOException

/**
 * An SSH transport failed. Messages and [cause] chains never contain a password, passphrase, key file content, or
 * other credential material.
 */
public sealed class SshTransportException(
    message: String,
    cause: Throwable?,
) : IOException(message, cause) {
    /** The SSH connection could not be established. */
    public class ConnectionFailed internal constructor(
        cause: Throwable?,
    ) : SshTransportException("SSH connection failed", cause)

    /** The server rejected every offered authentication method, or a credential could not be loaded. */
    public class AuthenticationFailed internal constructor(
        cause: Throwable?,
    ) : SshTransportException("SSH authentication failed", cause)

    /**
     * The server host key was rejected. [fingerprint] is the presented key's OpenSSH fingerprint and [reason] says
     * why the configured policy rejected it.
     */
    public class HostKeyRejected(
        public val host: String,
        public val port: Int,
        public val fingerprint: String,
        public val reason: Reason,
        cause: Throwable?,
    ) : SshTransportException("SSH host key for $host:$port was ${reason.name.lowercase()} ($fingerprint)", cause) {
        public enum class Reason {
            /** The store has no key of this algorithm for the endpoint. */
            UNKNOWN,

            /** The store has a different key of this algorithm for the endpoint. */
            CHANGED,
        }
    }

    /** The connection is closed, or the stream failed on either end. */
    public class SessionClosed internal constructor(
        message: String,
        cause: Throwable? = null,
    ) : SshTransportException(message, cause)

    /** An operation was refused before it started, because the transport reached a configured limit. */
    public class LimitExceeded internal constructor(
        message: String,
    ) : SshTransportException(message, null)

    /** The remote command did not finish within the configured wait. */
    public class RemoteExitTimeout internal constructor(
        timeoutMillis: Long,
    ) : SshTransportException("Remote command did not exit within $timeoutMillis ms", null)
}

/**
 * Settings for one SSH exec connection to `hc connect`.
 *
 * The transport runs [remoteCommand] as one exec request without a PTY; the remote login shell runs the quoted
 * command line. Standard output and standard input carry protocol bytes, and standard error only supplies
 * diagnostics through [SshExecTransport.stderrTail].
 *
 * Byte and pending-operation limits are checked before data is allocated or sent; timeouts apply per call. The
 * constructor throws [IllegalArgumentException] when a field is out of range, or when `host` or `user` contains
 * whitespace, NUL, or a separator that would build an ambiguous SSH target.
 */
public class SshExecConfig(
    public val host: String,
    public val user: String,
    public val credentials: SshCredentials,
    public val hostKeys: SshHostKeyVerification,
    remoteCommand: List<String> = listOf(DEFAULT_REMOTE_COMMAND, DEFAULT_REMOTE_SUBCOMMAND),
    public val port: Int = DEFAULT_SSH_PORT,
    public val connectTimeoutMillis: Int = DEFAULT_CONNECT_TIMEOUT_MILLIS,
    public val remoteExitTimeoutMillis: Long = DEFAULT_REMOTE_EXIT_TIMEOUT_MILLIS,
    public val stderrTailBytes: Int = LocalProcessConfig.DEFAULT_STDERR_TAIL_BYTES,
    public val maxPendingReads: Int = LocalProcessConfig.DEFAULT_MAX_PENDING_READS,
    public val maxPendingWrites: Int = LocalProcessConfig.DEFAULT_MAX_PENDING_WRITES,
    public val maxReadBytes: Int = LocalProcessConfig.DEFAULT_MAX_READ_BYTES,
    public val maxWriteBytes: Int = LocalProcessConfig.DEFAULT_MAX_WRITE_BYTES,
) {
    /** The exec command, split into an executable and its arguments. */
    public val remoteCommand: List<String> = java.util.Collections.unmodifiableList(ArrayList(remoteCommand))

    init {
        require(host.isNotBlank() && host.none { it.isWhitespace() || it == '\u0000' }) {
            "host must be a non-blank host name without whitespace"
        }
        require(user.isNotBlank() && user.none { it.isWhitespace() || it == '\u0000' || it == '@' || it == ':' }) {
            "user must be a non-blank user name without whitespace, '@', or ':'"
        }
        require(port in 1..MAX_PORT) { "port must be between 1 and $MAX_PORT" }
        require(this.remoteCommand.isNotEmpty()) { "remoteCommand must not be empty" }
        require(this.remoteCommand.all { it.isNotEmpty() && '\u0000' !in it }) {
            "remoteCommand elements must be non-empty and must not contain NUL"
        }
        require(connectTimeoutMillis in 1..MAX_CONNECT_TIMEOUT_MILLIS) {
            "connectTimeoutMillis must be between 1 and $MAX_CONNECT_TIMEOUT_MILLIS"
        }
        require(remoteExitTimeoutMillis in 1..MAX_REMOTE_EXIT_TIMEOUT_MILLIS) {
            "remoteExitTimeoutMillis must be between 1 and $MAX_REMOTE_EXIT_TIMEOUT_MILLIS"
        }
        require(stderrTailBytes in 0..LocalProcessConfig.MAX_STDERR_TAIL_BYTES) {
            "stderrTailBytes must be between 0 and ${LocalProcessConfig.MAX_STDERR_TAIL_BYTES}"
        }
        require(maxPendingReads in 1..LocalProcessConfig.MAX_PENDING_OPERATIONS) {
            "maxPendingReads must be between 1 and ${LocalProcessConfig.MAX_PENDING_OPERATIONS}"
        }
        require(maxPendingWrites in 1..LocalProcessConfig.MAX_PENDING_OPERATIONS) {
            "maxPendingWrites must be between 1 and ${LocalProcessConfig.MAX_PENDING_OPERATIONS}"
        }
        require(maxReadBytes in 1..LocalProcessConfig.MAX_IO_BYTES) {
            "maxReadBytes must be between 1 and ${LocalProcessConfig.MAX_IO_BYTES}"
        }
        require(maxWriteBytes in 1..LocalProcessConfig.MAX_IO_BYTES) {
            "maxWriteBytes must be between 1 and ${LocalProcessConfig.MAX_IO_BYTES}"
        }
    }

    /** The exec command as one POSIX shell word list, with every argument quoted for the remote shell. */
    internal fun commandLine(): String = remoteCommand.joinToString(" ") { quoteShellWord(it) }

    public companion object {
        public const val DEFAULT_REMOTE_COMMAND: String = "hc"
        public const val DEFAULT_REMOTE_SUBCOMMAND: String = "connect"
        public const val DEFAULT_CONNECT_TIMEOUT_MILLIS: Int = 15_000
        public const val MAX_CONNECT_TIMEOUT_MILLIS: Int = 120_000
        public const val DEFAULT_REMOTE_EXIT_TIMEOUT_MILLIS: Long = 5_000
        public const val MAX_REMOTE_EXIT_TIMEOUT_MILLIS: Long = 60_000
        private const val MAX_PORT = 65535

        internal fun quoteShellWord(word: String): String = "'" + word.replace("'", "'\\''") + "'"
    }
}
