package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.DocGetResult
import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PinnedCoreDocGetTest {
    @Test
    fun remoteDocumentDoesNotRewriteJsonOrChangeLocalState() =
        PinnedCoreFixture.start().use { peer ->
            peer.connect()
            PinnedCoreFixture.start().use { core ->
                val config = peer.transportConfig()
                val script = core.scratch.resolve("peer-route")
                val exports =
                    listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
                        .joinToString("\n") { "export $it='${config.environment.getValue(it)}'" }
                Files.writeString(
                    script,
                    """#!/bin/sh
                    |$exports
                    |exec '${config.executable}' connect
                    |
                    """.trimMargin(),
                )
                Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"))
                runBlocking {
                    withTimeout(60_000) {
                        val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                        try {
                            MachineAddRpc.add(
                                session,
                                name = OptionalNullable.Value("rohan"),
                                via = OptionalNullable.Value(script.toString()),
                            )
                            MachineConnectRpc.connect(session, "rohan")
                            val remote = OptionalNullable.Value("rohan")
                            val value =
                                Json.parseToJsonElement("""{"terminal":"t1","parent":"t2","nested":{"address":"t3"}}""")
                            DocSetRpc.set(session, "app", value, 0u, remote)
                            assertEquals(DocGetResult(value, 1u), DocGetRpc.get(session, "app", remote))
                            assertEquals(
                                DocGetResult(Json.parseToJsonElement("null"), 0u),
                                DocGetRpc.get(session, "app"),
                            )
                        } finally {
                            session.close()
                        }
                    }
                }
            }
        }

    @Test
    fun localValuesAndErrorsSurviveAReconnect() =
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(60_000) {
                    val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                    val values =
                        listOf(
                            "null",
                            "true",
                            "-12.5",
                            """"hello"""",
                            "[1,false,null]",
                            """{"nested":{"terminal":"t1"}}""",
                        ).map(Json::parseToJsonElement)
                    try {
                        for ((index, value) in values.withIndex()) {
                            val name = "doc.$index"
                            assertEquals(
                                DocGetResult(Json.parseToJsonElement("null"), 0u),
                                DocGetRpc.get(session, name),
                            )
                            DocSetRpc.set(session, name, value, 0u)
                            assertEquals(DocGetResult(value, 1u), DocGetRpc.get(session, name, OptionalNullable.Null))
                        }
                        for (name in listOf("", "bad/name", "t1", "Upper", ".leading", "café")) {
                            val error = assertFailsWith<RpcException> { DocGetRpc.get(session, name) }
                            assertEquals(-32602, error.code)
                            assertEquals(
                                "invalid_params",
                                error.data!!
                                    .jsonObject
                                    .getValue("kind")
                                    .jsonPrimitive.content,
                            )
                        }
                        assertEquals(DocGetResult(values.last(), 1u), DocGetRpc.get(session, "doc.5"))
                        val local = HelloRpc.result(session).core
                        for (selector in listOf(local.name, local.id)) {
                            assertEquals(
                                DocGetResult(values.last(), 1u),
                                DocGetRpc.get(session, "doc.5", OptionalNullable.Value(selector)),
                            )
                        }
                    } finally {
                        session.close()
                    }
                    core.stopServer()
                    core.connect().close()
                    val reopened = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                    try {
                        for ((index, value) in values.withIndex()) {
                            assertEquals(DocGetResult(value, 1u), DocGetRpc.get(reopened, "doc.$index"))
                        }
                    } finally {
                        reopened.close()
                    }
                }
            }
        }
}
