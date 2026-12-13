package dev.herdr.sdk.session

import dev.herdr.sdk.rpc.generated.OptionalNullable
import dev.herdr.sdk.rpc.generated.ServerStatusRpc
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ServerStatusRpcTest {
    @Test
    fun statusSendsOfficialMethodAndDecodesSchemaValues(): Unit =
        runBlocking {
            val transport =
                ScriptedTransport { request, _ ->
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    when (request.getValue("method").jsonPrimitive.content) {
                        "hello" -> {
                            plainResult(id, """{"generation":1,"framed":false}""")
                        }

                        "server.status" -> {
                            assertEquals(emptyMap(), request.getValue("params").jsonObject)
                            plainResult(id, STATUS_RESULT)
                        }

                        else -> {
                            error("Unexpected RPC method")
                        }
                    }
                }
            val session = HerdrSession.connect(transport)
            try {
                val result = ServerStatusRpc.status(session)
                assertEquals("core-opaque-id", result.core.id)
                assertEquals("test-core", result.core.name)
                assertEquals(
                    "\"core-next\"",
                    result.core.additionalProperties
                        .getValue("futureCoreField")
                        .toString(),
                )
                assertEquals(42u, result.pid)
                assertEquals(9000000000uL, result.uptimeMs)
                assertEquals(3u, result.live)
                assertEquals(7u, result.finished)
                assertEquals(1, result.holders.size)
                assertEquals("holder-instance", result.holders.single().instance)
                assertEquals(
                    "false",
                    result.holders
                        .single()
                        .additionalProperties
                        .getValue("futureHolderField")
                        .toString(),
                )
                assertEquals(OptionalNullable.Omitted, result.holder)
                assertEquals(OptionalNullable.Null, result.installedBy)
                assertEquals(OptionalNullable.Value(true), result.keepsRunningAfterLogout)
                assertEquals("true", result.additionalProperties.getValue("futureStatusField").toString())
            } finally {
                session.close()
            }
        }

    @Test
    fun statusDecodesMaximumUnsignedCounter(): Unit =
        runBlocking {
            val maximumCounters =
                STATUS_RESULT
                    .replace(LIVE_FIELD, """"live":18446744073709551615""")
                    .replace(FINISHED_FIELD, """"finished":18446744073709551615""")
                    .replace(TERMINALS_FIELD, """"terminals":18446744073709551615""")
            val session = HerdrSession.connect(statusTransport(maximumCounters))
            try {
                val status = ServerStatusRpc.status(session)
                assertEquals(ULong.MAX_VALUE, status.live)
                assertEquals(ULong.MAX_VALUE, status.finished)
                assertEquals(ULong.MAX_VALUE, status.holders.single().terminals)
            } finally {
                session.close()
            }
        }

    @Test
    fun statusRejectsInvalidJsonNumberTokens(): Unit =
        runBlocking {
            val invalidNumber = STATUS_RESULT.replace(LIVE_FIELD, """"live":+1""")
            val session = HerdrSession.connect(statusTransport(invalidNumber))
            try {
                assertFailsWith<IllegalArgumentException> { ServerStatusRpc.status(session) }
            } finally {
                session.close()
            }
        }

    @Test
    fun statusRejectsMissingAndNullRequiredFields(): Unit =
        runBlocking {
            val missingPid = STATUS_RESULT.replace(PID_FIELD_WITH_COMMA, "")
            val nullPid = STATUS_RESULT.replace(PID_FIELD, """"pid":null""")
            for (payload in listOf(missingPid, nullPid)) {
                val session = HerdrSession.connect(statusTransport(payload))
                try {
                    assertFailsWith<IllegalArgumentException> { ServerStatusRpc.status(session) }
                } finally {
                    session.close()
                }
            }
        }

    @Test
    fun statusDecodesUnsignedCountersBeyondUIntRange(): Unit =
        runBlocking {
            val wideCounters =
                STATUS_RESULT
                    .replace(LIVE_FIELD, """"live":4294967296""")
                    .replace(FINISHED_FIELD, """"finished":4294967296""")
                    .replace(TERMINALS_FIELD, """"terminals":4294967296""")
            val session = HerdrSession.connect(statusTransport(wideCounters))
            try {
                val status = ServerStatusRpc.status(session)
                assertEquals(4294967296uL, status.live)
                assertEquals(4294967296uL, status.finished)
                assertEquals(4294967296uL, status.holders.single().terminals)
            } finally {
                session.close()
            }
        }

    @Test
    fun statusRejectsQuotedBooleanFields(): Unit =
        runBlocking {
            val quotedCurrent = STATUS_RESULT.replace(CURRENT_FIELD, """"current":"true"""")
            val quotedLogout = STATUS_RESULT.replace(KEEPS_RUNNING_FIELD, """"keeps_running_after_logout":"false"""")
            for (payload in listOf(quotedCurrent, quotedLogout)) {
                val session = HerdrSession.connect(statusTransport(payload))
                try {
                    assertFailsWith<IllegalArgumentException> { ServerStatusRpc.status(session) }
                } finally {
                    session.close()
                }
            }
        }

    @Test
    fun statusRejectsNonCanonicalBooleanTokens(): Unit =
        runBlocking {
            val uppercaseCurrent = STATUS_RESULT.replace(CURRENT_FIELD, """"current":TRUE""")
            val capitalizedLogout = STATUS_RESULT.replace(KEEPS_RUNNING_FIELD, """"keeps_running_after_logout":False""")
            for (payload in listOf(uppercaseCurrent, capitalizedLogout)) {
                val session = HerdrSession.connect(statusTransport(payload))
                try {
                    assertFailsWith<IllegalArgumentException> { ServerStatusRpc.status(session) }
                } finally {
                    session.close()
                }
            }
        }

    @Test
    fun statusAcceptsIntegralJsonNumberSpellings(): Unit =
        runBlocking {
            val integralSpellings =
                STATUS_RESULT
                    .replace(LIVE_FIELD, """"live":3e0""")
                    .replace(FINISHED_FIELD, """"finished":7.0""")
                    .replace(TERMINALS_FIELD, """"terminals":2e0""")
            val session = HerdrSession.connect(statusTransport(integralSpellings))
            try {
                val status = ServerStatusRpc.status(session)
                assertEquals(3uL, status.live)
                assertEquals(7uL, status.finished)
                assertEquals(2uL, status.holders.single().terminals)
            } finally {
                session.close()
            }
        }

    @Test
    fun statusRejectsUnsignedIntegerOverflow(): Unit =
        runBlocking {
            val oversizedPid = STATUS_RESULT.replace(PID_FIELD, """"pid":4294967296""")
            val oversizedUptime = STATUS_RESULT.replace("9000000000", "18446744073709551616")
            for (payload in listOf(oversizedPid, oversizedUptime)) {
                val session = HerdrSession.connect(statusTransport(payload))
                try {
                    assertFailsWith<IllegalArgumentException> { ServerStatusRpc.status(session) }
                } finally {
                    session.close()
                }
            }
        }

    @Test
    fun statusRejectsMissingNullableFieldsThatAreSchemaRequired(): Unit =
        runBlocking {
            val missingCoreName = STATUS_RESULT.replace(CORE_NAME_FIELD_WITH_COMMA, "")
            val nullCoreName = STATUS_RESULT.replace(CORE_NAME_FIELD, """"name":null""")
            for (payload in listOf(missingCoreName, nullCoreName)) {
                val session = HerdrSession.connect(statusTransport(payload))
                try {
                    assertFailsWith<IllegalArgumentException> { ServerStatusRpc.status(session) }
                } finally {
                    session.close()
                }
            }
        }

    @Test
    fun statusDistinguishesOmittedNullAndValueForOptionalNullableFields(): Unit =
        runBlocking {
            val base = STATUS_RESULT.replace(INSTALLED_BY_NULL_WITH_COMMA, "")
            val withNull = base.replace(VERSION_FIELD_WITH_COMMA, """$VERSION_FIELD,"installed_by":null,""")
            val withValue = base.replace(VERSION_FIELD_WITH_COMMA, """$VERSION_FIELD,"installed_by":"nix",""")
            val expected =
                listOf(
                    base to OptionalNullable.Omitted,
                    withNull to OptionalNullable.Null,
                    withValue to OptionalNullable.Value("nix"),
                )
            for ((payload, installedBy) in expected) {
                val session = HerdrSession.connect(statusTransport(payload))
                try {
                    assertEquals(installedBy, ServerStatusRpc.status(session).installedBy)
                } finally {
                    session.close()
                }
            }
        }
}

private fun statusTransport(payload: String): ScriptedTransport =
    ScriptedTransport { request, _ ->
        val id =
            request
                .getValue("id")
                .jsonPrimitive.content
                .toLong()
        when (request.getValue("method").jsonPrimitive.content) {
            "hello" -> plainResult(id, """{"generation":1,"framed":false}""")
            "server.status" -> plainResult(id, payload)
            else -> error("Unexpected RPC method")
        }
    }

private const val STATUS_RESULT =
    """{"core":{"id":"core-opaque-id","name":"test-core","futureCoreField":"core-next"},"version":"0.1.23","pid":42,"uptime_ms":9000000000,"holders":[{"pid":8,"instance":"holder-instance","current":true,"terminals":2,"futureHolderField":false}],"live":3,"finished":7,"installed_by":null,"keeps_running_after_logout":true,"futureStatusField":true}"""

private const val PID_FIELD = """"pid":42"""
private const val PID_FIELD_WITH_COMMA = """"pid":42,"""
private const val CORE_NAME_FIELD = """"name":"test-core""""
private const val CORE_NAME_FIELD_WITH_COMMA = ""","name":"test-core""""
private const val VERSION_FIELD = """"version":"0.1.23""""
private const val VERSION_FIELD_WITH_COMMA = """"version":"0.1.23","""
private const val INSTALLED_BY_NULL_WITH_COMMA = """"installed_by":null,"""
private const val LIVE_FIELD = """"live":3"""
private const val FINISHED_FIELD = """"finished":7"""
private const val TERMINALS_FIELD = """"terminals":2"""
private const val CURRENT_FIELD = """"current":true"""
private const val KEEPS_RUNNING_FIELD = """"keeps_running_after_logout":true"""
