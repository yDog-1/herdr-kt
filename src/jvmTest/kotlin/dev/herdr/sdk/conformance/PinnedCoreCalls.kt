package dev.herdr.sdk.conformance

import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.TimeUnit

internal fun awaitReadText(
    conn: PinnedCoreFixture.Connection,
    id: Int,
    address: String,
    needle: String,
    millis: Long = 5_000L,
): String {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
    var last = ""
    while (System.nanoTime() < deadline) {
        val reply = conn.callJson(id, "terminal.read", """{"terminal":"$address"}""")
        last = reply.objectValue("result")!!.textValue("text")!!
        if (last.contains(needle)) return last
        Thread.sleep(50)
    }
    throw AssertionError("no '$needle' in a read of $address: $last")
}
