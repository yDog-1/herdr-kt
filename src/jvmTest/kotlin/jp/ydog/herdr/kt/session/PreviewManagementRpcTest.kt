package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.preview.MachineAccessRpc
import jp.ydog.herdr.kt.rpc.preview.MachineBlockRpc
import jp.ydog.herdr.kt.rpc.preview.NetworkInviteResult
import jp.ydog.herdr.kt.rpc.preview.NetworkLoginStartResult
import jp.ydog.herdr.kt.rpc.preview.PreviewManagementRpc
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

@OptIn(PreviewManagementRpc::class)
class PreviewManagementRpcTest {
    @Test
    fun inviteAndLoginRepliesOmitCredentialsFromTheirStringRepresentations() {
        val invite =
            NetworkInviteResult(
                id = "invite-id",
                token = "dummy-invite-token",
                admin = false,
                expiresAt = 1uL,
                qrSvg = OptionalNullable.Value("dummy-invite-qr"),
            )
        val login = NetworkLoginStartResult("https://example.invalid/login", "dummy-login-code", 60uL)

        assertFalse("dummy-invite-token" in invite.toString())
        assertFalse("dummy-invite-qr" in invite.toString())
        assertFalse("dummy-login-code" in login.toString())
    }

    @Test
    fun checksAdvertisementBeforeWritingAndEncodesTypedCall(): Unit =
        runBlocking {
            val requests = mutableListOf<JsonObject>()
            val transport =
                ScriptedTransport { request, _ ->
                    requests.add(request)
                    val id =
                        request
                            .getValue("id")
                            .jsonPrimitive.content
                            .toLong()
                    if (request.getValue("method").jsonPrimitive.content == "hello") {
                        plainResult(id, helloResult().replace(""""methods":[]""", """"methods":["machine.block"]"""))
                    } else {
                        plainResult(id, """{"key":"device-a","blocked":false}""")
                    }
                }
            val session = HerdrSession.connect(transport)
            try {
                val failure =
                    assertFailsWith<UnsupportedRpcMethodException> {
                        MachineAccessRpc.access(session, "device-a", admin = OptionalNullable.Null)
                    }
                assertEquals("machine.access", failure.method)
                assertEquals(1, requests.size)
                val result = MachineBlockRpc.block(session, "device-a", off = Optional.Value(true))
                assertEquals("device-a", result.key)
                assertEquals(false, result.blocked)
                assertEquals(
                    Json.parseToJsonElement(
                        """{"jsonrpc":"2.0","id":2,"method":"machine.block",""" +
                            """"params":{"machine":"device-a","off":true}}""",
                    ),
                    requests.last(),
                )
                assertEquals(2, requests.size)
            } finally {
                session.close()
            }
        }
}
