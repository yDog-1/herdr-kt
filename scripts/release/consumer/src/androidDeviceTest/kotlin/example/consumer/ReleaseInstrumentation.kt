package example.consumer

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import jp.ydog.herdr.kt.protocol.JsonLineCodec
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.herdr.kt.transport.ssh.resolved.SshCredentialLease
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout
import jp.ydog.herdr.kt.transport.ssh.resolved.openResolvedSshExec
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.InetAddress
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference

private const val SSH_TRUST_HOST = "packaged-core.invalid"

class ReleaseInstrumentation : Instrumentation() {
    private lateinit var arguments: Bundle

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        this.arguments = arguments
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            if (arguments.getString("ssh") == "true") {
                val port = requireNotNull(arguments.getString("port")).toInt()
                if (arguments.getString("wrongHostKey") == "true") {
                    val failure = try {
                        verifySsh(port, result)
                        error("Wrong host key was accepted")
                    } catch (rejected: SshTransportException.HostKeyRejected) {
                        rejected
                    }
                    check(failure.reason == SshTransportException.HostKeyRejected.Reason.CHANGED)
                    check(failure.host == SSH_TRUST_HOST && failure.port == port)
                    result.putString("result", "MAVEN_ANDROID_SSH_HOST_KEY_REJECTED")
                } else {
                    verifySsh(port, result)
                    result.putString("result", "MAVEN_ANDROID_SSH_CORE_PASS")
                }
                finish(Activity.RESULT_OK, result)
                return
            }
            val codec = JsonLineCodec()
            val message = "{\"jsonrpc\":\"2.0\"}"
            val expected = if (arguments.getString("negative") == "true") "wrong" else message
            check(codec.feed(codec.encode(message)).message == expected) { "decoded message mismatch" }
            result.putString("result", "MAVEN_ANDROID_PASS")
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            result.putString(
                "failure",
                if (arguments.getString("ssh") != "true") {
                    failure.stackTraceToString()
                } else {
                    when (failure) {
                        is SshTransportException.HostKeyRejected -> "SSH_HOST_KEY_REJECTED"
                        is SshTransportException.AuthenticationFailed -> "SSH_AUTHENTICATION_FAILED"
                        else -> "SSH_OTHER_FAILURE"
                    }
                },
            )
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun verifySsh(port: Int, result: Bundle) {
        val key = File(context.filesDir, "client_key")
        val unclaimedKey = AtomicReference<File?>(key)
        try {
            check(key.isFile) { "Missing private test key" }
            val lease = SshCredentialLease(SshCredentials.KeyFiles(listOf(key.toPath()))) { deleteKey(key) }
            runBlocking {
                withTimeout(30_000) {
                    val gateway = InetAddress.getByAddress(byteArrayOf(10, 0, 2, 2))
                    val hostKey = SshHostKey.fromBlob(Base64.getDecoder().decode(requireNotNull(arguments.getString("hostKey"))))
                    val store = InMemorySshHostKeyStore().apply { record(SSH_TRUST_HOST, port, hostKey) }
                    val transport = openResolvedSshExec(
                        config = SshExecConfig(
                            host = SSH_TRUST_HOST,
                            port = port,
                            user = requireNotNull(arguments.getString("user")),
                            credentials = SshCredentials.Password { error("Expected fixture key from credential provider") },
                            hostKeys = SshHostKeyVerification(store),
                            remoteCommand = listOf(requireNotNull(arguments.getString("command"))),
                        ),
                        addresses = listOf(gateway),
                        timeout = SshOpenTimeout(15_000),
                        credentialProvider = {
                            checkNotNull(unclaimedKey.getAndSet(null)) { "Fixture key is no longer available" }
                            lease
                        },
                    )
                    try {
                        check(!key.exists()) { "Credential lease did not delete the fixture key" }
                        val session = HerdrSession.connect(transport, framed = true)
                        try {
                            val hello = HelloRpc.result(session)
                            check(hello.framed) { "hello did not negotiate framed mode" }
                            check(hello.version == "0.1.23") { "unexpected hello version: ${hello.version}" }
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
        } finally {
            unclaimedKey.getAndSet(null)?.let(::deleteKey)
        }
    }

    private fun deleteKey(key: File) {
        check(!key.exists() || key.delete()) { "Could not delete private test key" }
    }
}
