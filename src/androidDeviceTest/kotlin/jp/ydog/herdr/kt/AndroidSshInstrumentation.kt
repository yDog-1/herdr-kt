package jp.ydog.herdr.kt

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.herdr.kt.transport.ssh.SshStreamLocalConfig
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.herdr.kt.transport.ssh.probeSshHostKey
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout
import jp.ydog.herdr.kt.transport.ssh.resolved.openResolvedSshStreamLocal
import jp.ydog.herdr.kt.transport.writeFully
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.InetAddress
import java.util.Base64

class AndroidSshInstrumentation : Instrumentation() {
    private lateinit var arguments: Bundle

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        this.arguments = arguments
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val key = File(context.filesDir, "client_key")
        try {
            if (arguments.getString("streamlocalSmoke") == "true") {
                runStreamlocalSdk(key)
            } else {
                runBlocking {
                    withTimeout(30_000) {
                        val host = "10.0.2.2"
                        val port = requireNotNull(arguments.getString("port")).toInt()
                        val hostKey = fixtureHostKey(host, port, result)
                        check(key.isFile) { "Missing private test key in instrumentation files directory" }
                        val store = InMemorySshHostKeyStore().apply { record(host, port, hostKey) }
                        val transport =
                            SshExecTransport.open(
                                SshExecConfig(
                                    host = host,
                                    port = port,
                                    user = requireNotNull(arguments.getString("user")),
                                    credentials = SshCredentials.KeyFiles(listOf(key.toPath())),
                                    hostKeys = SshHostKeyVerification(store),
                                    remoteCommand = listOf(requireNotNull(arguments.getString("command"))),
                                ),
                            )
                        try {
                            val session = HerdrSession.connect(transport, framed = true)
                            try {
                                check(ServerStatusRpc.status(session).version == "0.1.23")
                                if (arguments.getString("coreRpcError") == "true") {
                                    try {
                                        TerminalGetRpc.get(session, terminal = "nonexistent-sample-terminal")
                                    } catch (failure: RpcException) {
                                        result.putInt("rpcErrorCode", failure.code)
                                        throw failure
                                    }
                                }
                            } finally {
                                session.close()
                            }
                        } finally {
                            transport.close()
                        }
                    }
                }
            }
            check(key.delete()) { "Could not delete private test key" }
            result.putString(
                "result",
                if (arguments.getString("streamlocalSmoke") == "true") "ANDROID_SSH_STREAMLOCAL_SDK_PASS" else "ANDROID_SSH_CORE_PASS",
            )
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            if (key.exists() && !key.delete()) {
                result.putString("cleanupFailure", "Could not delete private test key")
            }
            result.putString(
                "failure",
                when (failure) {
                    is SshTransportException.HostKeyRejected -> "SSH_HOST_KEY_REJECTED"
                    is SshTransportException.AuthenticationFailed -> "SSH_AUTHENTICATION_FAILED"
                    else -> "SSH_OTHER_FAILURE"
                },
            )
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private suspend fun fixtureHostKey(
        host: String,
        port: Int,
        result: Bundle,
    ): SshHostKey {
        val expected = SshHostKey.fromBlob(Base64.getDecoder().decode(requireNotNull(arguments.getString("hostKey"))))
        if (arguments.getString("probeHostKey") != "true") return expected
        val observed = probeSshHostKey(host, port, SshOpenTimeout(10_000))
        check(observed == expected) { "Probed host key differs from the fixture key" }
        result.putString("hostKeyProbe", "ANDROID_SSH_HOST_KEY_PROBE_PASS")
        return observed
    }

    private fun runStreamlocalSdk(key: File) =
        runBlocking {
            withTimeout(30_000) {
                val host = "10.0.2.2"
                val port = requireNotNull(arguments.getString("port")).toInt()
                val hostKey = SshHostKey.fromBlob(Base64.getDecoder().decode(requireNotNull(arguments.getString("hostKey"))))
                val store = InMemorySshHostKeyStore().apply { record(host, port, hostKey) }
                val socketPath = requireNotNull(arguments.getString("socketPath"))

                fun config(path: String) =
                    SshStreamLocalConfig(
                        host = host,
                        port = port,
                        user = requireNotNull(arguments.getString("user")),
                        credentials = SshCredentials.KeyFiles(listOf(key.toPath())),
                        hostKeys = SshHostKeyVerification(store),
                        socketPath = path,
                    )
                val addresses = listOf(InetAddress.getByName(host))
                val failure =
                    try {
                        openResolvedSshStreamLocal(config("$socketPath.missing"), addresses, SshOpenTimeout(10_000)).close()
                        null
                    } catch (error: SshTransportException.ConnectionFailed) {
                        error
                    }
                check(failure != null) { "Missing socket unexpectedly opened" }
                val transport = openResolvedSshStreamLocal(config(socketPath), addresses, SshOpenTimeout(10_000))
                try {
                    val payload = ByteArray(4096) { (it * 73).toByte() }
                    transport.writeFully(payload)
                    val reply = ByteArray(payload.size)
                    var read = 0
                    while (read < reply.size) {
                        val count = transport.read(reply, read, reply.size - read)
                        check(count > 0) { "Premature EOF after $read bytes" }
                        read += count
                    }
                    check(reply.contentEquals(payload.reversedArray())) { "Streamlocal binary response differs" }
                    check(transport.read(ByteArray(1)) == -1) { "Expected EOF from streamlocal peer" }
                } finally {
                    transport.close()
                    transport.close()
                }
            }
        }
}
