package dev.herdr.sdk.session

import dev.herdr.sdk.protocol.requireIsolatedCoreExecutable
import dev.herdr.sdk.transport.LocalProcessConfig
import dev.herdr.sdk.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HerdrSessionCoreInteropTest {
    @Test
    fun discoversThePinnedCoreOverPlainMode() =
        runBlocking {
            val session = connectToPinnedCore(framed = false)
            try {
                assertEquals(
                    "false",
                    session.hello
                        .getValue("framed")
                        .jsonPrimitive.content,
                )
                val discovered = session.call("rpc.discover")
                val pinnedSchema = Json.parseToJsonElement(Files.readString(Path.of("schema/hc.openrpc.json")))
                assertEquals(pinnedSchema, discovered, "rpc.discover differs from the pinned OpenRPC schema")
                assertAdvertisedHelloMatchesDiscovery(session.hello, discovered, pinnedSchema)
            } finally {
                session.close()
            }
        }

    @Test
    fun negotiatesAndCallsThePinnedCoreOverFramedMode() =
        runBlocking {
            val session = connectToPinnedCore(framed = true)
            try {
                val result = session.call("terminal.list").jsonObject
                assertTrue(result["terminals"] is kotlinx.serialization.json.JsonArray)
                assertTrue(result["machines"] is kotlinx.serialization.json.JsonArray)
                val discovered = session.call("rpc.discover")
                val pinnedSchema = Json.parseToJsonElement(Files.readString(Path.of("schema/hc.openrpc.json")))
                assertEquals(pinnedSchema, discovered, "rpc.discover differs from the pinned OpenRPC schema")
                assertAdvertisedHelloMatchesDiscovery(session.hello, discovered, pinnedSchema)
                assertEquals(
                    "0.1.23",
                    session.hello
                        .getValue("version")
                        .jsonPrimitive.content,
                )
            } finally {
                session.close()
            }
        }
}

private suspend fun connectToPinnedCore(framed: Boolean): HerdrSession {
    val configured = System.getenv("HERDR_CORE_EXECUTABLE")
    assumeTrue("Run this test through scripts/build-03/lifecycle.py", configured != null)
    val systemEnvironment = System.getenv()
    val executable = requireIsolatedCoreExecutable(systemEnvironment)
    val environment =
        systemEnvironment.filterKeys { key ->
            key in
                setOf(
                    "HOME",
                    "HC_SESSION",
                    "XDG_RUNTIME_DIR",
                    "XDG_STATE_HOME",
                    "XDG_CONFIG_HOME",
                    "XDG_CACHE_HOME",
                    "XDG_DATA_HOME",
                )
        }
    val transport =
        LocalProcessTransport.start(
            LocalProcessConfig(
                executable = executable,
                arguments = listOf("connect"),
                environment = environment,
            ),
        )
    return HerdrSession.connect(transport, framed)
}

private fun assertAdvertisedHelloMatchesDiscovery(
    hello: JsonObject,
    discovered: JsonElement,
    pinnedSchema: JsonElement,
) {
    val features = (hello.getValue("features") as JsonArray).map { it.jsonPrimitive.content }
    assertTrue("framed" in features)
    assertTrue("automatic_input" in features)
    assertTrue("resize_notifications" in features)

    val schemaMethods = pinnedSchema.jsonObject.getValue("methods") as JsonArray
    val schemaNames =
        schemaMethods.map {
            it.jsonObject
                .getValue("name")
                .jsonPrimitive.content
        }
    val discoveredNames =
        (discovered.jsonObject.getValue("methods") as JsonArray).map {
            it.jsonObject
                .getValue("name")
                .jsonPrimitive.content
        }
    val helloNames = (hello.getValue("methods") as JsonArray).map { it.jsonPrimitive.content }
    assertEquals(schemaNames, discoveredNames, "rpc.discover method order differs from the pinned schema")
    assertEquals(schemaNames, helloNames, "hello.methods differs from the pinned schema")
}
