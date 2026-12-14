package jp.ydog.herdr.kt.transport.ssh

import jp.ydog.herdr.kt.transport.TransportLimits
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
        /** Host name passed to the connection. */
        public val host: String,
        /** Port passed to the connection. */
        public val port: Int,
        /** OpenSSH SHA-256 fingerprint of the rejected key. */
        public val fingerprint: String,
        /** Whether the key was unknown or had changed. */
        public val reason: Reason,
        cause: Throwable?,
    ) : SshTransportException("SSH host key for $host:$port was ${reason.name.lowercase()} ($fingerprint)", cause) {
        /** Result of comparing the presented key with the trusted keys for this endpoint. */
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
    /** Remote SSH host name or address. */
    public val host: String,
    /** Account on the remote SSH server. */
    public val user: String,
    /** Authentication method and credential provider. */
    public val credentials: SshCredentials,
    /** Trusted key store and policy for keys not in it. */
    public val hostKeys: SshHostKeyVerification,
    remoteCommand: List<String> = listOf(DEFAULT_REMOTE_COMMAND, DEFAULT_REMOTE_SUBCOMMAND),
    /** Remote SSH port, from 1 to 65535. */
    public val port: Int = DEFAULT_SSH_PORT,
    /** Timeout in milliseconds passed to the SSH connection and exec-channel setup. */
    public val connectTimeoutMillis: Int = DEFAULT_CONNECT_TIMEOUT_MILLIS,
    /** Milliseconds [SshExecTransport.awaitExit] waits for command exit. */
    public val remoteExitTimeoutMillis: Long = DEFAULT_REMOTE_EXIT_TIMEOUT_MILLIS,
    /** Maximum remote standard-error bytes retained. Zero disables retention. */
    public val stderrTailBytes: Int = TransportLimits.DEFAULT_STDERR_TAIL_BYTES,
    /** Maximum read calls allowed to be in progress or queued. */
    public val maxPendingReads: Int = TransportLimits.DEFAULT_MAX_PENDING_READS,
    /** Maximum write calls allowed to be in progress or queued. */
    public val maxPendingWrites: Int = TransportLimits.DEFAULT_MAX_PENDING_WRITES,
    /** Maximum bytes accepted by one read call. */
    public val maxReadBytes: Int = TransportLimits.DEFAULT_MAX_READ_BYTES,
    /** Maximum bytes accepted by one write call. */
    public val maxWriteBytes: Int = TransportLimits.DEFAULT_MAX_WRITE_BYTES,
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
        require(stderrTailBytes in 0..TransportLimits.MAX_STDERR_TAIL_BYTES) {
            "stderrTailBytes must be between 0 and ${TransportLimits.MAX_STDERR_TAIL_BYTES}"
        }
        require(maxPendingReads in 1..TransportLimits.MAX_PENDING_OPERATIONS) {
            "maxPendingReads must be between 1 and ${TransportLimits.MAX_PENDING_OPERATIONS}"
        }
        require(maxPendingWrites in 1..TransportLimits.MAX_PENDING_OPERATIONS) {
            "maxPendingWrites must be between 1 and ${TransportLimits.MAX_PENDING_OPERATIONS}"
        }
        require(maxReadBytes in 1..TransportLimits.MAX_IO_BYTES) {
            "maxReadBytes must be between 1 and ${TransportLimits.MAX_IO_BYTES}"
        }
        require(maxWriteBytes in 1..TransportLimits.MAX_IO_BYTES) {
            "maxWriteBytes must be between 1 and ${TransportLimits.MAX_IO_BYTES}"
        }
    }

    /** The exec command as one POSIX shell word list, with every argument quoted for the remote shell. */
    internal fun commandLine(): String = remoteCommand.joinToString(" ") { quoteShellWord(it) }

    /** Default remote command and supported SSH timeout bounds. */
    public companion object {
        /** Executable used when no remote command is supplied. */
        public const val DEFAULT_REMOTE_COMMAND: String = "hc"

        /** Argument that selects the Herdr byte-stream protocol. */
        public const val DEFAULT_REMOTE_SUBCOMMAND: String = "connect"

        /** Default timeout in milliseconds for SSH setup. */
        public const val DEFAULT_CONNECT_TIMEOUT_MILLIS: Int = 15_000

        /** Largest accepted timeout in milliseconds for SSH setup. */
        public const val MAX_CONNECT_TIMEOUT_MILLIS: Int = 120_000

        /** Default remote exit wait in milliseconds. */
        public const val DEFAULT_REMOTE_EXIT_TIMEOUT_MILLIS: Long = 5_000

        /** Largest accepted remote exit wait in milliseconds. */
        public const val MAX_REMOTE_EXIT_TIMEOUT_MILLIS: Long = 60_000
        private const val MAX_PORT = 65535

        internal fun quoteShellWord(word: String): String = "'" + word.replace("'", "'\\''") + "'"
    }
}
