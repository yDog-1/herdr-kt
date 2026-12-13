package dev.herdr.sdk.conformance

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Public wire contract of the pinned Core, observed through the isolated fixture.
 *
 * These assertions are the public-contract part of `tests/m0.rs::plain_mode_speaks_json_rpc_lines`
 * and `tests/m0.rs::the_schema_is_openrpc_and_the_committed_file_matches_the_code`. They do not
 * close those class B rows. The rows close when the same assertions run through the SDK session.
 */
class PinnedCoreWireContractTest {
    @Test
    fun helloAndDiscoveryMatchThePinnedContract() {
        PinnedCoreFixture.start().use { core ->
            core.connect()

            val hello = core.callJson(1, "hello", "{}")
            assertEquals(1, hello["id"]?.jsonPrimitive?.content?.toInt())
            val helloResult = hello["result"]!!.jsonObject
            assertEquals("0.1.23", helloResult["version"]!!.jsonPrimitive.content)
            assertEquals(1, helloResult["generation"]!!.jsonPrimitive.content.toInt())
            assertEquals("false", helloResult["framed"]!!.jsonPrimitive.content)

            val discover = core.callJson(2, "rpc.discover", "{}")
            val discovered = discover["result"]!!
            assertEquals(committedSchema(), discovered)

            val helloMethods = helloResult["methods"]!!.jsonArray.map { it.jsonPrimitive.content }
            val discoveredMethods =
                discovered.jsonObject["methods"]!!
                    .jsonArray
                    .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            assertEquals(discoveredMethods, helloMethods)
            assertTrue(
                helloMethods.containsAll(listOf("hello", "server.status", "server.stop", "rpc.discover")),
                "required methods missing from $helloMethods",
            )

            val unknown = core.callRaw("""{"jsonrpc":"2.0","id":3,"method":"no.such","params":{}}""")
            assertEquals(-32601, unknown.errorCode())
            assertEquals("unknown_method", unknown.errorKind())

            val bad = core.callRaw("""{"jsonrpc":"2.0","id":4,"method":"hello","params":{"framed":"yes"}}""")
            assertEquals(-32602, bad.errorCode())
            assertEquals("invalid_params", bad.errorKind())

            val parse = core.callRaw("not json")
            assertEquals(-32700, parse.errorCode())
        }
    }

    private fun committedSchema(): JsonElement {
        val path = repositoryRoot().resolve("schema/hc.openrpc.json")
        assertTrue(Files.isRegularFile(path), "committed schema missing at $path")
        return Json.parseToJsonElement(Files.readString(path))
    }

    private fun repositoryRoot(): Path {
        var current: Path? = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (current != null) {
            if (Files.isRegularFile(current.resolve("schema/hc.openrpc.json"))) {
                return current
            }
            current = current.parent
        }
        error("schema/hc.openrpc.json not found above ${System.getProperty("user.dir")}")
    }

    private fun JsonObject.errorCode(): Int? =
        this["error"]
            ?.jsonObject
            ?.get("code")
            ?.jsonPrimitive
            ?.content
            ?.toInt()

    private fun JsonObject.errorKind(): String? =
        this["error"]
            ?.jsonObject
            ?.get("data")
            ?.jsonObject
            ?.get("kind")
            ?.jsonPrimitive
            ?.content
}
