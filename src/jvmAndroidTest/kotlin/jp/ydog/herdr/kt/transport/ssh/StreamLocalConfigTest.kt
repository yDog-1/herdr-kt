package jp.ydog.herdr.kt.transport.ssh

import kotlin.test.Test
import kotlin.test.assertFailsWith

class StreamLocalConfigTest {
    @Test
    fun rejectsRelativeNulAndInvalidUnicodePaths() {
        for (path in listOf("relative.sock", "/bad\u0000socket", "/bad\ud800socket")) {
            assertFailsWith<IllegalArgumentException> {
                SshStreamLocalConfig(
                    host = "example.test",
                    user = "user",
                    credentials = SshCredentials.Password { charArrayOf('x') },
                    hostKeys = SshHostKeyVerification(InMemorySshHostKeyStore()),
                    socketPath = path,
                )
            }
        }
    }
}
