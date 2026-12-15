package example.consumer

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import jp.ydog.herdr.kt.protocol.JsonLineCodec
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.Base64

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
                if (arguments.getString("wrongHostKey") == "true") {
                    val failure = try {
                        verifySsh()
                        error("Wrong host key was accepted")
                    } catch (rejected: SshTransportException.HostKeyRejected) {
                        rejected
                    }
                    check(failure.reason == SshTransportException.HostKeyRejected.Reason.CHANGED)
                    result.putString("result", "MAVEN_ANDROID_SSH_HOST_KEY_REJECTED")
                } else {
                    verifySsh()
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
            result.putString("failure", failure.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun verifySsh() {
        val key = File(context.filesDir, "client_key")
        try {
            runBlocking {
                withTimeout(30_000) {
                    val host = "10.0.2.2"
                    val port = requireNotNull(arguments.getString("port")).toInt()
                    val hostKey = SshHostKey.fromBlob(Base64.getDecoder().decode(requireNotNull(arguments.getString("hostKey"))))
                    check(key.isFile) { "Missing private test key" }
                    val store = InMemorySshHostKeyStore().apply { record(host, port, hostKey) }
                    val transport = SshExecTransport.open(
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
                            val hello = HelloRpc.result(session)
                            check(hello.framed) { "hello did not negotiate framed mode" }
                            check(hello.version == "0.1.23") { "unexpected hello version: ${hello.version}" }
                            check(ServerStatusRpc.status(session).version == "0.1.23")
                        } finally {
                            session.close()
                        }
                    } finally {
                        transport.close()
                    }
                }
            }
        } finally {
            check(!key.exists() || key.delete()) { "Could not delete private test key" }
        }
    }
}
