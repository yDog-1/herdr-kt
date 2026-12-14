package jp.ydog.herdr.kt.conformance

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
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
            val conn = core.connect()

            val hello = conn.callJson(1, "hello")
            assertEquals(1, hello.intValue("id"))
            val helloResult = hello.objectValue("result")!!
            assertEquals("0.1.23", helloResult.textValue("version"))
            assertEquals(1, helloResult.intValue("generation"))
            assertEquals("false", helloResult.textValue("framed"))
            assertEquals(32, helloResult.objectValue("core")!!.textValue("id")!!.length)

            val discover = conn.callJson(2, "rpc.discover")
            val discovered = discover.objectValue("result")!!
            assertEquals(CommittedSchema.document(), discovered)

            val helloMethods = helloResult.arrayValue("methods")!!.map { it.jsonPrimitive.content }
            val discoveredMethods =
                discovered.arrayValue("methods")!!.map { it.jsonObject.textValue("name")!! }
            assertEquals(discoveredMethods, helloMethods)
            assertTrue(
                helloMethods.containsAll(listOf("hello", "server.status", "server.stop", "rpc.discover")),
                "required methods missing from $helloMethods",
            )
            discovered.arrayValue("methods")!!.forEach { declared ->
                val method = declared.jsonObject
                assertTrue(method.textValue("description")!!.isNotEmpty(), "missing description: $method")
                assertNotNull(method.arrayValue("params"), "missing params: $method")
                assertTrue(
                    method.objectValue("result")!!.objectValue("schema") != null,
                    "missing result schema: $method",
                )
            }

            val unknown = conn.callRaw("""{"jsonrpc":"2.0","id":3,"method":"no.such","params":{}}""")
            assertEquals(-32601, unknown.errorCode())
            assertEquals("unknown_method", unknown.errorKind())

            val bad = conn.callRaw("""{"jsonrpc":"2.0","id":4,"method":"hello","params":{"framed":"yes"}}""")
            assertEquals(-32602, bad.errorCode())
            assertEquals("invalid_params", bad.errorKind())

            val parse = conn.callRaw("not json")
            assertEquals(-32700, parse.errorCode())
        }
    }
}
