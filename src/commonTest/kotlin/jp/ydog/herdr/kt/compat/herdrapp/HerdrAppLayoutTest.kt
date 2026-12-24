package jp.ydog.herdr.kt.compat.herdrapp

import jp.ydog.herdr.kt.rpc.generated.Terminal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HerdrAppLayoutTest {
    private fun terminal(
        address: String,
        labels: Map<String, String> = emptyMap(),
    ) = Terminal(address, labels, emptyList(), "", "running", 0u, "", 80u, 24u)

    // Shape derived from herdr-app v0.1.21, 4e6c8b3b3a146925aeae9069d4c06d328c2c44a1, src/mirror.rs and src/layout.rs.
    private val document =
        Json.parseToJsonElement(
            """{
      "ignored":{"future":true},"spaces":[{"id":"s","name":"Work","tabs":[{"id":"t","name":"Main","root":
        {"id":"root","type":"row","children":[
          {"id":"p","type":"block","content":{"terminal":"one"}},
          {"id":"m","type":"block","content":{"mod":"clock"}},
          {"id":"missing","type":"block","content":{"terminal":"gone"}},
          {"id":"future","type":"new-kind"},
          {"id":"col","type":"column","children":[{"id":"stack","type":"stack","children":[]}]}],
         "floating":[{"id":"float","content":{"terminal":"two"},"edge":"top"}]}}]},
        {"id":"empty","name":"Empty","tabs":[{"id":"blank"},{"id":"aaa","name":"Second"}]}]}
    """,
        )

    @Test fun documentPlacementAndFloatingPreserveIdentity() {
        val one = terminal("mac/one", mapOf("herdr.space" to "wrong", "herdr.tab" to "other"))
        val two = terminal("mac/two")
        val extra = terminal("mac/extra", mapOf("herdr.space" to "s", "herdr.tab" to "t"))
        val later = terminal("mac/later", mapOf("herdr.space" to "z", "herdr.tab" to "z"))
        val last = terminal("mac/last", mapOf("herdr.space" to "a", "herdr.tab" to "a"))
        val snapshot = HerdrAppLayout.resolve(listOf(one, two, extra, later, last, terminal("one")), document, "mac")
        assertEquals(DocumentSource.SUPPORTED, snapshot.source)
        assertEquals(listOf("s", "empty", "z", "a"), snapshot.spaces.map { it.id })
        assertEquals(listOf("Work", "Empty", "z", "a"), snapshot.spaces.map { it.name })
        assertEquals(
            "Main",
            snapshot.spaces[0]
                .tabs
                .single()
                .name,
        )
        assertEquals(listOf("blank", "aaa"), snapshot.spaces[1].tabs.map { it.id })
        assertEquals(emptyList(), assertIs<LayoutNode.Container>(snapshot.spaces[1].tabs[0].root).children)
        assertEquals(listOf(extra), snapshot.spaces[0].tabs[0].labelOnlyTerminals)
        val root = assertIs<LayoutNode.Container>(snapshot.spaces[0].tabs[0].root)
        assertEquals(ContainerKind.ROW, root.kind)
        val pane = assertIs<LayoutNode.TerminalPane>(root.children[0])
        assertEquals(PaneId("p"), pane.id)
        assertEquals(TerminalAddress("mac/one"), pane.address)
        assertEquals(one, pane.terminal)
        assertIs<LayoutNode.ModPane>(root.children[1])
        assertEquals(null, assertIs<LayoutNode.TerminalPane>(root.children[2]).terminal)
        assertIs<LayoutNode.Unknown>(root.children[3])
        val column = assertIs<LayoutNode.Container>(root.children[4])
        assertEquals(ContainerKind.COLUMN, column.kind)
        assertEquals(ContainerKind.STACK, assertIs<LayoutNode.Container>(column.children.single()).kind)
        assertEquals(two, assertIs<LayoutNode.TerminalPane>(root.floating.single()).terminal)
        assertTrue(snapshot.diagnostics.any { it.message.contains("conflict") })
        assertTrue(snapshot.diagnostics.any { it.path.endsWith("children[2].content.terminal") })
        assertEquals(emptyList(), snapshot.unplaced)
    }

    @Test fun labelsAndUnplacedAreRetainedInOrderForMissingAndUnsupportedDocuments() {
        val first = terminal("a", mapOf("herdr.space" to "s"))
        val second = terminal("b", mapOf("herdr.space" to "s", "herdr.tab" to "t"))
        val loose = terminal("c")
        for (doc in listOf(null, JsonNull, Json.parseToJsonElement("[]"))) {
            val result = HerdrAppLayout.resolve(listOf(first, second, loose, terminal("peer/z")), doc)
            assertEquals(listOf(first), result.spaces.single().labelOnlyTerminals)
            assertEquals(
                listOf(second),
                result.spaces
                    .single()
                    .tabs
                    .single()
                    .labelOnlyTerminals,
            )
            assertEquals(listOf(loose), result.unplaced)
            assertEquals(
                if (doc is JsonArray) DocumentSource.UNSUPPORTED else DocumentSource.ABSENT,
                result.source,
            )
        }
        assertEquals(
            DocumentSource.SUPPORTED,
            HerdrAppLayout.resolve(emptyList(), Json.parseToJsonElement("{}")).source,
        )
    }

    @Test fun depthLimitKeepsUnrelatedSiblings() {
        var node: JsonElement = Json.parseToJsonElement("""{"id":"leaf","type":"row","children":[]}""")
        repeat(150) {
            node =
                JsonObject(
                    mapOf(
                        "id" to JsonPrimitive("deep"),
                        "type" to JsonPrimitive("row"),
                        "children" to JsonArray(listOf(node)),
                    ),
                )
        }
        val root =
            JsonObject(
                mapOf(
                    "id" to JsonPrimitive("r"),
                    "type" to JsonPrimitive("row"),
                    "children" to
                        JsonArray(
                            listOf(
                                node,
                                Json.parseToJsonElement("""{"id":"ok","type":"block","content":{"mod":"clock"}}"""),
                            ),
                        ),
                ),
            )
        val doc =
            JsonObject(
                mapOf(
                    "spaces" to
                        JsonArray(
                            listOf(
                                JsonObject(
                                    mapOf(
                                        "id" to JsonPrimitive("s"),
                                        "tabs" to
                                            JsonArray(
                                                listOf(
                                                    JsonObject(mapOf("id" to JsonPrimitive("t"), "root" to root)),
                                                ),
                                            ),
                                    ),
                                ),
                            ),
                        ),
                ),
            )
        val result = HerdrAppLayout.resolve(emptyList(), doc)
        val parsed =
            assertIs<LayoutNode.Container>(
                result.spaces
                    .single()
                    .tabs
                    .single()
                    .root,
            )
        assertIs<LayoutNode.ModPane>(parsed.children[1])
        assertTrue(result.diagnostics.any { it.message.contains("depth limit") })
    }

    @Test fun invalidNamesAndIdsReportDiagnosticsWithoutLosingSiblings() {
        val doc =
            Json.parseToJsonElement(
                """{"spaces":[{"id":7,"name":false,"tabs":[
                {"id":[],"name":{},"root":{"id":3,"type":"block","content":{"mod":"ok"}}},
                {"id":"good"}]},{"id":"other"}]}""",
            )
        val result = HerdrAppLayout.resolve(emptyList(), doc)
        assertEquals(listOf("", "other"), result.spaces.map { it.id })
        assertEquals(listOf("", "good"), result.spaces[0].tabs.map { it.id })
        assertEquals(
            listOf(
                "$.spaces[0].id",
                "$.spaces[0].name",
                "$.spaces[0].tabs[0].id",
                "$.spaces[0].tabs[0].root.id",
                "$.spaces[0].tabs[0].name",
            ),
            result.diagnostics.map { it.path },
        )
    }

    @Test fun damagedEntriesKeepValidSiblings() {
        val damaged =
            Json
                .parseToJsonElement(
                    """{"spaces":[false,{"id":"ok","tabs":[4,{"id":"t","root":
                    {"id":"r","type":"row","children":[false,{"id":"m","type":"block","content":{"mod":"x"}}]}}]}]}""",
                )
        val result = HerdrAppLayout.resolve(emptyList(), damaged)
        val root =
            assertIs<LayoutNode.Container>(
                result.spaces
                    .single()
                    .tabs
                    .single()
                    .root,
            )
        assertIs<LayoutNode.ModPane>(root.children.single())
        assertEquals(
            listOf("$.spaces[0]", "$.spaces[1].tabs[0]", "$.spaces[1].tabs[1].root.children[0]"),
            result.diagnostics.map { it.path },
        )
    }
}
