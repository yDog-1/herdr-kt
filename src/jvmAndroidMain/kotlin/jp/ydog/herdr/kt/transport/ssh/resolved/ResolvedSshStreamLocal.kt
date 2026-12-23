package jp.ydog.herdr.kt.transport.ssh.resolved

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.ResolvedSshRoute
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshOpenBudget
import jp.ydog.herdr.kt.transport.ssh.SshStreamLocalConfig
import jp.ydog.herdr.kt.transport.ssh.SshStreamLocalTransport
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.herdr.kt.transport.ssh.resolvedSshOpens
import java.net.InetAddress

/**
 * Opens [config]'s remote Unix domain socket without a remote command or PTY.
 *
 * [addresses] provide routing only. Host-key verification uses [config]'s host and port. The SDK uses
 * [credentialProvider] instead of the configured credentials when a provider is supplied. [timeout] covers
 * setup through delivery of the transport, including credential loading and opening the channel.
 *
 * An unsupported or denied channel, or an unavailable socket, throws [SshTransportException.ConnectionFailed].
 * Expiry throws [SshOpenTimeoutException]. The caller owns the returned transport and must close it.
 */
public suspend fun openResolvedSshStreamLocal(
    config: SshStreamLocalConfig,
    addresses: List<InetAddress>,
    timeout: SshOpenTimeout,
    credentialProvider: SshCredentialProvider? = null,
): ByteStreamTransport {
    val budget = SshOpenBudget(timeout)
    val snapshot = addresses.toList()
    require(snapshot.isNotEmpty()) { "At least one resolved SSH address is required" }
    require(snapshot.all { !it.isAnyLocalAddress && !it.isMulticastAddress }) {
        "Resolved SSH addresses must not be unspecified or multicast"
    }
    return resolvedSshOpens.openStream(ResolvedSshRoute(snapshot, budget)) { attempt ->
        val session = SshExecTransport.connectSession(config.connectionConfig, true, credentialProvider, attempt)
        SshStreamLocalTransport.start(config, session, attempt)
    }
}
