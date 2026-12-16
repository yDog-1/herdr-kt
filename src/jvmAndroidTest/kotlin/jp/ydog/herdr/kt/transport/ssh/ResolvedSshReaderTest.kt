package jp.ydog.herdr.kt.transport.ssh

import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ResolvedSshReaderTest {
    @Test
    fun slotIsReusableOnlyAfterUnhandedReaderExits() =
        runBlocking {
            val running = CompletableDeferred<Thread>()
            val finish = CountDownLatch(1)
            ResolvedSshOpens(1).use { opens ->
                try {
                    assertFailsWith<SshTransportException.ConnectionFailed> {
                        opens.open(route()) { attempt ->
                            val factory = attempt.readerFactory(ThreadFactory { daemonThread("fixture-ssh-reader", it::run) })
                            factory
                                .newThread {
                                    running.complete(Thread.currentThread())
                                    check(finish.await(10, TimeUnit.SECONDS))
                                }.start()
                            throw SshTransportException.ConnectionFailed(null)
                        }
                    }
                    withTimeout(5_000) { running.await() }
                    assertFailsWith<SshTransportException.LimitExceeded> {
                        opens.open(route()) { error("slot was reused while its unhanded reader was running") }
                    }
                } finally {
                    finish.countDown()
                }
                withTimeout(5_000) {
                    while (true) {
                        try {
                            val reader = running.await()
                            opens
                                .open(route()) {
                                    assertFalse(reader.isAlive)
                                    throw SshTransportException.ConnectionFailed(null)
                                }.close()
                            error("fixture setup should have failed")
                        } catch (_: SshTransportException.LimitExceeded) {
                            delay(10)
                        } catch (_: SshTransportException.ConnectionFailed) {
                            break
                        }
                    }
                }
            }
        }

    private fun route() =
        ResolvedSshRoute(
            listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))),
            SshOpenBudget(SshOpenTimeout(5_000)),
        )
}
