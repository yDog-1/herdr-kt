package jp.ydog.herdr.kt.conformance

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.TimeUnit

/** Encodes [text] as a JSON string, for a request whose params carry a shell script. */
internal fun jsonQuoted(text: String): String = JsonPrimitive(text).toString()

/** Polls `terminal.get` until the record matches [predicate], or fails after [millis]. */
internal fun awaitRecord(
    conn: PinnedCoreFixture.Connection,
    id: Int,
    address: String,
    millis: Long = 10_000L,
    predicate: (JsonObject) -> Boolean,
): JsonObject {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
    var last: JsonObject? = null
    while (System.nanoTime() < deadline) {
        val reply = conn.callJson(id, "terminal.get", """{"terminal":"$address"}""")
        last = reply.objectValue("result")!!
        if (predicate(last)) return last
        Thread.sleep(50)
    }
    throw AssertionError("$address never matched; the last record was $last")
}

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
