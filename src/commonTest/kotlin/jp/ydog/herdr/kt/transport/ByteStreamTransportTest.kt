package jp.ydog.herdr.kt.transport

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals

class ByteStreamTransportTest {
    @Test
    fun writeFullyRetriesPartialWritesAndPreservesTheRequestedRange() =
        runBlocking {
            val transport = PartialWriteTransport(maxWriteBytes = 2)
            val source = byteArrayOf(9, 1, 2, 3, 8)

            transport.writeFully(source, offset = 1, length = 3)

            assertContentEquals(byteArrayOf(1, 2, 3), transport.receivedBytes())
        }
}

private class PartialWriteTransport(
    private val maxWriteBytes: Int,
) : ByteStreamTransport {
    private val received = mutableListOf<Byte>()

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int = -1

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val accepted = minOf(length, maxWriteBytes)
        for (index in offset until offset + accepted) received += source[index]
        return accepted
    }

    override fun close() = Unit

    fun receivedBytes(): ByteArray = received.toByteArray()
}
