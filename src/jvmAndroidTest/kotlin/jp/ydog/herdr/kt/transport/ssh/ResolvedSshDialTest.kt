package jp.ydog.herdr.kt.transport.ssh

import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeoutException
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ResolvedSshDialTest {
    @Test
    fun fallsBackAfterTcpConnectFails() {
        val dial =
            DialFixture { attempt, _ ->
                if (attempt == 1) throw IOException("fixture connect failed")
            }

        assertSame(dial.open(), dial.sockets.last())
        assertEquals(ENDPOINTS, dial.endpoints)
        assertTrue(dial.sockets.first().isClosed)
        dial.sockets.last().close()
    }

    @Test
    fun selectedDeadlineAfterRegistrationStopsBeforeConnectOrAnotherAllocation() {
        val dial = DialFixture()
        dial.afterRegistration = { dial.stopped = SshOpenTimeoutException(TIMEOUT) }

        assertFailsWith<SshOpenTimeoutException> { dial.open() }
        assertEquals(1, dial.sockets.size)
        assertTrue(dial.sockets.single().isClosed)
        assertTrue(dial.endpoints.isEmpty())
    }

    @Test
    fun selectedCancellationAfterTcpFailureStopsBeforeAnotherAllocation() {
        val dial =
            DialFixture { _, fixture ->
                fixture.stopped = CancellationException("fixture cancelled")
                throw IOException("fixture connect failed")
            }

        assertFailsWith<CancellationException> { dial.open() }
        assertEquals(1, dial.sockets.size)
        assertTrue(dial.sockets.single().isClosed)
    }

    @Test
    fun registrationFailureDoesNotQualifyForFallback() {
        val dial = DialFixture()
        val failure = IOException("fixture registration failed")
        dial.afterRegistration = { throw failure }

        assertSame(failure, assertFailsWith<IOException> { dial.open() })
        assertEquals(1, dial.sockets.size)
        assertTrue(dial.sockets.single().isClosed)
        assertTrue(dial.endpoints.isEmpty())
    }

    private class DialFixture(
        private val connect: (Int, DialFixture) -> Unit = { _, _ -> },
    ) : ResolvedOpenControl {
        val endpoints = mutableListOf<InetSocketAddress>()
        val sockets = mutableListOf<Socket>()
        var stopped: Throwable? = null
        var afterRegistration: () -> Unit = {}

        override fun checkOpening() {
            stopped?.let { throw it }
        }

        override fun registerSocket(socket: Socket) = afterRegistration()

        override fun forgetSocket(socket: Socket): Boolean = true

        override fun registerReader(thread: Thread) = Unit

        fun open(): Socket {
            val route = ResolvedSshRoute(ENDPOINTS.map { it.address }, SshOpenBudget(TIMEOUT))
            val factory = SshOpenAttempt(route, this).socketFactory(TIMEOUT.millis, ::allocate)
            return checkNotNull(factory).createSocket("saved-host.invalid", PORT)
        }

        private fun allocate(): Socket =
            object : Socket() {
                override fun connect(
                    endpoint: SocketAddress,
                    timeout: Int,
                ) {
                    endpoints += endpoint as InetSocketAddress
                    connect(endpoints.size, this@DialFixture)
                }
            }.also(sockets::add)
    }

    private companion object {
        const val PORT = 2222
        val TIMEOUT = SshOpenTimeout(5_000)
        val ENDPOINTS = listOf(1, 2).map { InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, it.toByte())), PORT) }
    }
}
