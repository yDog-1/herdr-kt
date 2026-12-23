package jp.ydog.herdr.kt.transport.ssh

import jp.ydog.herdr.kt.transport.TransportLimits

/** Settings for an SSH direct-streamlocal connection to a remote Unix socket. */
public class SshStreamLocalConfig(
    public val host: String,
    public val user: String,
    public val credentials: SshCredentials,
    public val hostKeys: SshHostKeyVerification,
    public val socketPath: String,
    public val port: Int = DEFAULT_SSH_PORT,
    public val connectTimeoutMillis: Int = SshExecConfig.DEFAULT_CONNECT_TIMEOUT_MILLIS,
    public val maxPendingReads: Int = TransportLimits.DEFAULT_MAX_PENDING_READS,
    public val maxPendingWrites: Int = TransportLimits.DEFAULT_MAX_PENDING_WRITES,
    public val maxReadBytes: Int = TransportLimits.DEFAULT_MAX_READ_BYTES,
    public val maxWriteBytes: Int = TransportLimits.DEFAULT_MAX_WRITE_BYTES,
) {
    internal val connectionConfig: SshExecConfig =
        SshExecConfig(
            host = host,
            user = user,
            credentials = credentials,
            hostKeys = hostKeys,
            port = port,
            connectTimeoutMillis = connectTimeoutMillis,
            maxPendingReads = maxPendingReads,
            maxPendingWrites = maxPendingWrites,
            maxReadBytes = maxReadBytes,
            maxWriteBytes = maxWriteBytes,
        )

    init {
        require(socketPath.startsWith('/') && '\u0000' !in socketPath) {
            "socketPath must be absolute and must not contain NUL"
        }
        require(Charsets.UTF_8.newEncoder().canEncode(socketPath)) { "socketPath must be valid Unicode" }
    }
}
