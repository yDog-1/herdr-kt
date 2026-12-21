package jp.ydog.herdr.kt.transport.ssh.resolved

import jp.ydog.herdr.kt.transport.ssh.ResolvedSshRoute
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshOpenBudget
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import java.io.IOException
import java.net.InetAddress

/**
 * A total, monotonic open budget in milliseconds. Valid values are 1 through
 * [SshExecConfig.MAX_CONNECT_TIMEOUT_MILLIS].
 */
public class SshOpenTimeout(
    public val millis: Int,
) {
    init {
        require(millis in 1..SshExecConfig.MAX_CONNECT_TIMEOUT_MILLIS) { "SSH open timeout is out of range" }
    }
}

/** The total open budget expired before the caller received the transport. */
public class SshOpenTimeoutException internal constructor(
    public val timeout: SshOpenTimeout,
) : IOException("SSH open timed out after ${timeout.millis} ms")

/**
 * Supplies credentials for a single open on its blocking setup worker.
 *
 * Acquisition may outlive a timed-out or cancelled caller. If acquisition throws, the provider is responsible for
 * cleaning up any resources it acquired before returning a lease. Do not block on user input.
 */
public fun interface SshCredentialProvider {
    /**
     * Acquires fresh credentials and transfers responsibility for releasing them to the opening worker.
     * A null lease from Java is an authentication failure.
     */
    public fun acquire(): SshCredentialLease
}

/**
 * Credentials and their cleanup for one open. Use [release] to remove temporary key files or release other
 * provider-owned resources. The setup worker calls it once, after the SSH library finishes loading [credentials],
 * even if the load fails or the caller has stopped waiting. If release throws, the SDK does not retry it and
 * does not connect; an active caller receives a redacted authentication failure. Do not reuse a lease across opens.
 */
public class SshCredentialLease(
    public val credentials: SshCredentials,
    private val release: () -> Unit,
) {
    internal fun releaseCredentials(): Unit = release()
}

/**
 * Opens an SSH exec transport using the caller's already-resolved [addresses], in order. A TCP failure can advance
 * to the next address; once connected, SSH is attempted only once. The addresses are copied before setup starts and
 * must be nonempty and contain no unspecified or multicast addresses. The SDK does not resolve the configured host.
 * Strict host-key verification uses the host and port in [config], never a dial address.
 *
 * [timeout] covers setup (including credential loading, TCP, handshake, and exec) through delivery of the
 * transport. The per-phase connect timeout in [config] still caps connection operations. A non-null
 * [credentialProvider] supplies the only credentials for this open. The SDK does not load or fall back to
 * the configured credentials when a provider is present, even if acquisition, loading, or release fails.
 * Without a provider, the SDK uses the configured credentials directly.
 *
 * The setup worker clears the SSH library's loaded private key identities before starting the exec channel or
 * when credential loading or authentication fails. After cancellation or expiry, cleanup waits for the setup
 * worker to leave credential loading or authentication. This does not guarantee erasure of every in-memory copy.
 *
 * The SDK admits at most four resolved opens at a time. If all slots are busy, the call throws
 * [SshTransportException.LimitExceeded] without starting SSH setup or calling the provider. A slot remains
 * occupied until setup, the delivery invocation, and any cleanup finish, and the caller exits the open.
 * Cleanup joins an unhanded SSH reader. It requests stderr shutdown by closing its stream and interrupting
 * the drain, without joining the drain. A blocked provider or host-key store can hold a slot after timeout.
 * A transferred transport does not use a slot, but its delivery invocation can still be running and holding
 * the open slot. If dispatch throws, the SDK closes an unclaimed transport without retrying delivery; the
 * slot remains occupied if the waiter never exits.
 *
 * The SDK reports credential setup failures as [SshTransportException.AuthenticationFailed] without the original
 * throwable. This includes exceptions and errors thrown by credential callbacks, even if a callback throws
 * a cancellation or a JVM error. Parent coroutine cancellation remains cancellation. The SDK cannot guarantee
 * recovery from an unusable JVM.
 *
 * The caller owns the returned transport and must close it. Expiry throws [SshOpenTimeoutException]; other SSH
 * failures use [SshTransportException]. Invalid addresses throw [IllegalArgumentException]. Cancellation or
 * expiry closes resources the caller did not receive, but does not interrupt arbitrary provider or host-key store
 * code or undo an exec request the server already received.
 */
public suspend fun openResolvedSshExec(
    config: SshExecConfig,
    addresses: List<InetAddress>,
    timeout: SshOpenTimeout,
    credentialProvider: SshCredentialProvider? = null,
): SshExecTransport {
    val budget = SshOpenBudget(timeout)
    val snapshot = addresses.toList()
    require(snapshot.isNotEmpty()) { "At least one resolved SSH address is required" }
    require(snapshot.all { !it.isAnyLocalAddress && !it.isMulticastAddress }) {
        "Resolved SSH addresses must not be unspecified or multicast"
    }
    return SshExecTransport.openResolved(config, ResolvedSshRoute(snapshot, budget), credentialProvider)
}
