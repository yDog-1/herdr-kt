package jp.ydog.herdr.kt.protocol

import kotlin.test.Test
import kotlin.test.assertFailsWith

class JsonLineCodecAllocationTest {
    @Test
    fun rejectsLargeUtf8InputBeforeAllocatingItsEncodedCopy() {
        val message = "猫".repeat(10_000_000)

        assertFailsWith<JsonLineException> {
            JsonLineCodec(JsonLineLimits(maxLineBytes = 1)).encode(message)
        }
    }
}
