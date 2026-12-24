package jp.ydog.herdr.kt.compat.herdrapp

import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@JvmInline public value class PaneId(
    public val value: String,
)

@JvmInline public value class TerminalAddress(
    public val value: String,
)

public enum class DocumentSource { ABSENT, SUPPORTED, UNSUPPORTED }

public enum class ContainerKind { ROW, COLUMN, STACK }

public data class LayoutDiagnostic(
    public val path: String,
    public val message: String,
)

public data class LayoutSnapshot(
    public val spaces: List<LayoutSpace>,
    public val unplaced: List<Terminal>,
    public val source: DocumentSource,
    public val diagnostics: List<LayoutDiagnostic>,
)

public data class LayoutSpace(
    public val id: String,
    public val name: String,
    public val tabs: List<LayoutTab>,
    public val labelOnlyTerminals: List<Terminal>,
)

public data class LayoutTab(
    public val id: String,
    public val name: String,
    public val root: LayoutNode?,
    public val labelOnlyTerminals: List<Terminal>,
)

public sealed interface LayoutNode {
    public val id: PaneId
    public val floating: List<LayoutNode>

    public data class Container(
        override val id: PaneId,
        public val kind: ContainerKind,
        public val children: List<LayoutNode>,
        override val floating: List<LayoutNode>,
    ) : LayoutNode

    public data class TerminalPane(
        override val id: PaneId,
        public val address: TerminalAddress,
        public val terminal: Terminal?,
        override val floating: List<LayoutNode>,
    ) : LayoutNode

    public data class ModPane(
        override val id: PaneId,
        public val name: String,
        override val floating: List<LayoutNode>,
    ) : LayoutNode

    public data class Unknown(
        override val id: PaneId,
        public val type: String?,
        override val floating: List<LayoutNode>,
    ) : LayoutNode
}

/** Read-only interpretation of the Herdr App v0.1.21 shared document. */
public object HerdrAppLayout {
    /**
     * Watches local terminal inventory and the shared layout on an already-connected framed [session].
     * Each collection opens its own subscription, which it closes on cancellation without closing [session].
     * Read failures keep prior successful values and are retried. Session loss emits a final
     * [LayoutWatchConnection.DISCONNECTED] state. To reconnect, open a new session and collect again.
     *
     * @throws IllegalArgumentException on collection of a plain-mode session.
     * @throws jp.ydog.herdr.kt.events.SubscriptionEndedException if Core closes only the event channel.
     */
    public fun watch(session: HerdrSession): Flow<LayoutWatchState> = watchLayout(session)

    /** [machine] is the configured remote address prefix, or null for local terminals. */
    public fun resolve(
        terminals: List<Terminal>,
        document: JsonElement? = null,
        machine: String? = null,
    ): LayoutSnapshot = LayoutResolver(terminals, machine).resolve(document)

    /** The two Core reads are not atomic. RPC errors are propagated. */
    public suspend fun load(
        session: HerdrSession,
        machine: String? = null,
    ): LayoutSnapshot {
        val list = TerminalListRpc.list(session, all = Optional.Value(true))
        val on = if (machine == null) OptionalNullable.Omitted else OptionalNullable.Value(machine)
        val document = DocGetRpc.get(session, "herdr-app", on).value
        val core = HelloRpc.result(session).core
        val local = machine == null || machine == core.id || machine == core.name
        val remote = if (local) null else list.machines.firstOrNull { it.name == machine || it.id == machine }
        val snapshot = resolve(list.terminals, document, if (local) null else remote?.name ?: machine)
        return if (!local && remote == null) {
            snapshot.copy(
                diagnostics =
                    snapshot.diagnostics +
                        LayoutDiagnostic(
                            "$",
                            "Machine selector $machine could not be mapped to a configured address prefix",
                        ),
            )
        } else {
            snapshot
        }
    }
}

private const val MAX_LAYOUT_DEPTH = 128

private class LayoutResolver(
    terminals: List<Terminal>,
    private val machine: String?,
) {
    private val scoped =
        terminals.filter { terminal ->
            val prefix = terminal.address.substringBefore('/', "")
            if (machine == null) '/' !in terminal.address else prefix == machine && '/' in terminal.address
        }
    private val byAddress = scoped.associateBy { it.address }
    private val claimed = mutableSetOf<String>()
    private val diagnostics = mutableListOf<LayoutDiagnostic>()
    private val spaces = mutableListOf<SpaceBuilder>()
    private val spacesById = mutableMapOf<String, SpaceBuilder>()

    fun resolve(document: JsonElement?): LayoutSnapshot {
        val source =
            when {
                document == null || document == JsonNull -> {
                    DocumentSource.ABSENT
                }

                document !is JsonObject || (document["spaces"] != null && document["spaces"] !is JsonArray) -> {
                    issue("$", "Unsupported document: expected an object with a spaces array")
                    DocumentSource.UNSUPPORTED
                }

                else -> {
                    parseSpaces(document["spaces"] as? JsonArray ?: JsonArray(emptyList()))
                    DocumentSource.SUPPORTED
                }
            }
        val unplaced = mutableListOf<Terminal>()
        for (terminal in scoped.filterNot { it.address in claimed }) {
            val spaceId = terminal.labels["herdr.space"]?.takeIf { it.isNotEmpty() }
            if (spaceId == null) {
                unplaced.add(terminal)
                continue
            }
            val space =
                spacesById.getOrPut(spaceId) { SpaceBuilder(spaceId, spaceId).also { spaces.add(it) } }
            val tabId = terminal.labels["herdr.tab"]?.takeIf { it.isNotEmpty() }
            if (tabId == null) {
                space.labelOnly.add(terminal)
            } else {
                val tab =
                    space.tabsById.getOrPut(tabId) { TabBuilder(tabId, tabId, null).also { space.tabs.add(it) } }
                tab.labelOnly.add(terminal)
            }
        }
        return LayoutSnapshot(spaces.map { it.build() }, unplaced, source, diagnostics.toList())
    }

    private fun parseSpaces(array: JsonArray) {
        array.forEachIndexed { i, value ->
            val path = "$.spaces[$i]"
            val obj = value as? JsonObject
            if (obj == null) {
                issue(path, "Expected space object")
                return@forEachIndexed
            }
            val id = checkedString(obj, "id", path)
            val space = SpaceBuilder(id, checkedString(obj, "name", path))
            spaces.add(space)
            spacesById.putIfAbsent(id, space)
            val tabs = obj["tabs"]
            if (tabs != null && tabs !is JsonArray) issue("$path.tabs", "Expected tab array")
            (tabs as? JsonArray)?.forEachIndexed { j, tab -> parseTab(space, tab, "$path.tabs[$j]") }
        }
    }

    private fun parseTab(
        space: SpaceBuilder,
        value: JsonElement,
        path: String,
    ) {
        val obj = value as? JsonObject
        if (obj == null) {
            issue(path, "Expected tab object")
            return
        }
        val id = checkedString(obj, "id", path)
        val root =
            if ("root" in obj) {
                parseNode(obj.getValue("root"), "$path.root", space.id, id, 0)
            } else {
                LayoutNode.Container(PaneId(""), ContainerKind.ROW, emptyList(), emptyList())
            }
        val tab = TabBuilder(id, checkedString(obj, "name", path), root)
        space.tabs.add(tab)
        space.tabsById.putIfAbsent(id, tab)
    }

    private fun parseNode(
        value: JsonElement,
        path: String,
        space: String,
        tab: String,
        depth: Int,
    ): LayoutNode? {
        val obj = value as? JsonObject
        if (depth >= MAX_LAYOUT_DEPTH || obj == null) {
            issue(path, if (depth >= MAX_LAYOUT_DEPTH) "Layout depth limit exceeded" else "Expected node object")
            return null
        }
        val id = PaneId(checkedString(obj, "id", path))
        val floats = parseFloating(obj, path, space, tab)
        val type = obj.string("type")
        val kind =
            when (type) {
                "row" -> ContainerKind.ROW
                "column" -> ContainerKind.COLUMN
                "stack" -> ContainerKind.STACK
                else -> null
            }
        return if (kind != null) {
            val children = obj["children"]
            if (children !is JsonArray) issue("$path.children", "Expected children array")
            val nodes =
                (children as? JsonArray)?.mapIndexedNotNull { i, child ->
                    parseNode(child, "$path.children[$i]", space, tab, depth + 1)
                } ?: emptyList()
            LayoutNode.Container(id, kind, nodes, floats)
        } else if (type == "block") {
            parseBlock(id, obj["content"], path, space, tab, floats)
        } else {
            issue("$path.type", "Unknown node type: $type")
            LayoutNode.Unknown(id, type, floats)
        }
    }

    private fun parseFloating(
        obj: JsonObject,
        path: String,
        space: String,
        tab: String,
    ): List<LayoutNode> {
        val floats = mutableListOf<LayoutNode>()
        val floating = obj["floating"]
        if (floating != null && floating !is JsonArray) issue("$path.floating", "Expected floating array")
        (floating as? JsonArray)?.forEachIndexed { index, float ->
            val floatPath = "$path.floating[$index]"
            val floatObj = float as? JsonObject
            if (floatObj == null) {
                issue(floatPath, "Expected floating object")
            } else {
                floats.add(
                    parseBlock(
                        PaneId(checkedString(floatObj, "id", floatPath)),
                        floatObj["content"],
                        floatPath,
                        space,
                        tab,
                        emptyList(),
                    ),
                )
            }
        }
        return floats
    }

    private fun parseBlock(
        id: PaneId,
        content: JsonElement?,
        path: String,
        space: String,
        tab: String,
        floating: List<LayoutNode>,
    ): LayoutNode {
        val obj = content as? JsonObject
        val terminalId = obj?.string("terminal")
        val mod = obj?.string("mod")
        return if (terminalId != null) {
            val address = if (machine == null) terminalId else "$machine/$terminalId"
            val terminal = byAddress[address]
            if (terminal == null) {
                issue("$path.content.terminal", "Terminal $address was not found")
            } else {
                claimed.add(address)
                val labelSpace = terminal.labels["herdr.space"]?.takeIf { it.isNotEmpty() }
                val labelTab = terminal.labels["herdr.tab"]?.takeIf { it.isNotEmpty() }
                val spaceConflict = labelSpace != null && labelSpace != space
                val tabConflict = labelTab != null && labelTab != tab
                if (spaceConflict || tabConflict) {
                    issue("$path.content.terminal", "Terminal $address labels conflict with document placement")
                }
            }
            LayoutNode.TerminalPane(id, TerminalAddress(address), terminal, floating)
        } else if (mod != null) {
            LayoutNode.ModPane(id, mod, floating)
        } else {
            issue("$path.content", "Unknown or damaged block content")
            LayoutNode.Unknown(id, "block", floating)
        }
    }

    private fun checkedString(
        obj: JsonObject,
        key: String,
        path: String,
    ): String {
        val value = obj.string(key)
        if (key in obj && value == null) issue("$path.$key", "Expected string")
        return value ?: ""
    }

    private fun issue(
        path: String,
        message: String,
    ) {
        diagnostics.add(LayoutDiagnostic(path, message))
    }
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private class SpaceBuilder(
    val id: String,
    val name: String,
) {
    val tabs = mutableListOf<TabBuilder>()
    val tabsById = mutableMapOf<String, TabBuilder>()
    val labelOnly = mutableListOf<Terminal>()

    fun build() = LayoutSpace(id, name, tabs.map { it.build() }, labelOnly.toList())
}

private class TabBuilder(
    val id: String,
    val name: String,
    val root: LayoutNode?,
) {
    val labelOnly = mutableListOf<Terminal>()

    fun build() = LayoutTab(id, name, root, labelOnly.toList())
}
