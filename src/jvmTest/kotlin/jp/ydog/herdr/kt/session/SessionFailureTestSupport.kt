package jp.ydog.herdr.kt.session

import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * Attach and return the session failure the bad stream frame must cause.
 *
 * The reply and the bad frame arrive in one read. Routing registers the channel and completes the
 * call before the next frame fails the session, but the waiter may resume after that failure has
 * already cleared the channel map. The failure is the behavior under test, not which coroutine
 * observes it first, so every legal ordering must surface a [SessionException] with the same cause.
 */
internal suspend fun attachAndExpectSessionFailure(
    session: HerdrSession,
    message: String,
): SessionException {
    val callFailure = runCatching { session.call("terminal.attach", ATTACH_PARAMS) }.exceptionOrNull()
    val stream = session.stream(1u)
    val failure =
        when {
            callFailure != null -> {
                callFailure
            }

            stream != null -> {
                assertFailsWith<SessionException> {
                    withTimeout(1_000) { stream.receive() }
                }
            }

            else -> {
                assertFailsWith<SessionException> { session.call("server.status") }
            }
        }
    assertIs<SessionException>(failure, "expected a session failure carrying $message")
    return failure
}

private val ATTACH_PARAMS: JsonObject =
    Json.parseToJsonElement("""{"cols":80,"rows":24,"terminal":"t1"}""").jsonObject
