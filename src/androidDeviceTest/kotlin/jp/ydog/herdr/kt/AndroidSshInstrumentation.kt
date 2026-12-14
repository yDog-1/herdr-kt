package jp.ydog.herdr.kt

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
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
            runBlocking {
                withTimeout(30_000) {
                    val host = "10.0.2.2"
                    val port = requireNotNull(arguments.getString("port")).toInt()
                    val hostKey = SshHostKey.fromBlob(Base64.getDecoder().decode(requireNotNull(arguments.getString("hostKey"))))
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
                        } finally {
                            session.close()
                        }
                    } finally {
                        transport.close()
                    }
                }
            }
            check(key.delete()) { "Could not delete private test key" }
            result.putString("result", "ANDROID_SSH_CORE_PASS")
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            if (key.exists() && !key.delete()) {
                result.putString("cleanupFailure", "Could not delete private test key")
            }
            result.putString("failure", failure.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        }
    }
}
