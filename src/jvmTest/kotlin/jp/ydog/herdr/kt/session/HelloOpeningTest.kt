package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.rpc.generated.CoreInfo
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HelloOpeningTest {
    @Test
    fun openingSerializesEveryPinnedOptionAndNegotiatesFraming(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    assertEquals("hello", request.methodName())
                    assertEquals(
                        Json
                            .parseToJsonElement(
                                """{"calls_you":"peer","core":{"id":"id","name":"name"},""" +
                                    """"features":["resize_notifications"],"framed":true,"generation":1}""",
                            ).jsonObject,
                        request.getValue("params").jsonObject,
                    )
                    plainResult(request.requestId(), helloResult(framed = true))
                }
            val session =
                HelloRpc.connect(
                    transport,
                    callsYou = OptionalNullable.Value("peer"),
                    core = OptionalNullable.Value(CoreInfo("id", "name")),
                    features = Optional.Value(listOf("resize_notifications")),
                    framed = Optional.Value(true),
                    generation = OptionalNullable.Value(1u),
                )
            try {
                assertTrue(HelloRpc.result(session).framed)
            } finally {
                session.close()
            }
        }

    @Test
    fun openingDistinguishesOmissionAndExplicitNull(): Unit =
        runBlocking {
            for (explicitNull in listOf(false, true)) {
                val transport =
                    ScriptedTransport { request, _ ->
                        val expected =
                            if (explicitNull) """{"calls_you":null,"core":null,"generation":null}""" else "{}"
                        assertEquals(
                            Json.parseToJsonElement(expected).jsonObject,
                            request.getValue("params").jsonObject,
                        )
                        plainResult(request.requestId(), helloResult())
                    }
                val session =
                    HelloRpc.connect(
                        transport,
                        callsYou = if (explicitNull) OptionalNullable.Null else OptionalNullable.Omitted,
                        core = if (explicitNull) OptionalNullable.Null else OptionalNullable.Omitted,
                        generation = if (explicitNull) OptionalNullable.Null else OptionalNullable.Omitted,
                    )
                try {
                    assertEquals(false, HelloRpc.result(session).framed)
                } finally {
                    session.close()
                }
            }
        }
}
