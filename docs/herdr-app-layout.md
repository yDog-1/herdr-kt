# List terminals by Herdr App space and tab

`HerdrAppLayout` is a read-only helper for JVM and Android. It interprets the
shared `herdr-app` document, not the desktop window's private state. Use an
existing `HerdrSession` and call `HerdrAppLayout.load(session)` for the local
machine. To select another machine, pass its configured name or ID, for example
`machine = "peer"`.

`load` uses `TerminalListRpc.list(session, all = Optional.Value(true))`
and `DocGetRpc.get(session, "herdr-app", on = ...)`. It includes retained
finished terminals and applies no label filter, so terminals started with plain
`hc run` can appear under **Unplaced**. To reuse records you already fetched,
pass the records and the matching document's JSON value to
`HerdrAppLayout.resolve`. For `resolve`, pass the machine name used as a
prefix on terminal addresses, not a Core machine ID.

```kotlin
import jp.ydog.herdr.kt.compat.herdrapp.HerdrAppLayout
import jp.ydog.herdr.kt.compat.herdrapp.LayoutNode
import jp.ydog.herdr.kt.session.HerdrSession

suspend fun printTerminalGroups(session: HerdrSession, machine: String? = null) {
    val snapshot = HerdrAppLayout.load(session, machine)

    for (space in snapshot.spaces) {
        println(space.name.ifEmpty { space.id })
        for (tab in space.tabs) {
            println("  ${tab.name.ifEmpty { tab.id }}")
            for (address in tab.root.addresses()) println("    $address")
            for (terminal in tab.labelOnlyTerminals) println("    ${terminal.address}")
        }
        for (terminal in space.labelOnlyTerminals) println("  ${terminal.address} (no tab)")
    }
    if (snapshot.unplaced.isNotEmpty()) {
        println("Unplaced")
        for (terminal in snapshot.unplaced) println("  ${terminal.address}")
    }
    for (diagnostic in snapshot.diagnostics) println("${diagnostic.path}: ${diagnostic.message}")
}

private fun LayoutNode?.addresses(): Sequence<String> = sequence {
    when (val node = this@addresses) {
        is LayoutNode.TerminalPane -> yield(node.terminal?.address ?: "${node.address.value} (missing)")
        is LayoutNode.Container -> for (child in node.children) yieldAll(child.addresses())
        else -> Unit
    }
    for (floating in this@addresses?.floating.orEmpty()) yieldAll(floating.addresses())
}
```

The document supplies space and tab order, names, and pane placement. Its
placement takes precedence over conflicting labels. The reader preserves empty
tabs, mod panes, and terminal references that did not resolve. Pane IDs are
not terminal addresses. Floating attachments are retained without geometry.

For terminals not placed by the document, a nonempty `herdr.space` label
selects a space and an optional `herdr.tab` label selects a tab within it.
Additional groups come after document groups in terminal-list order. These
terminals have no document pane ID or layout position. A tab label alone does
not place a terminal.

A missing document, including a stored JSON null, or an unsupported document
shape leaves labels as the only grouping source. Check `snapshot.source` and
`snapshot.diagnostics` to distinguish fallback from a partially readable
document. The reader ignores unknown fields and retains valid siblings of
unknown or over-deep nodes. `doc.get.version` is a write revision, not an App
format version.

The SDK sends no mutation RPCs. An RPC error is returned to the caller, not
treated as a missing document. The reads are not atomic, so an unresolved
terminal reference does not prove that a terminal was deleted. Keep rendering,
focus, navigation, and mutations in the client.

## Watch the local inventory and layout

Use `HerdrAppLayout.watch(session)` with an already-connected framed session.
Each collection opens its own unfiltered event subscription, then reads the
local terminal list and shared document. The watcher uses events to decide
what to read again, not to patch the last result. A `missed` notification
triggers both reads. Heartbeats do not trigger any reads.

```kotlin
HerdrAppLayout.watch(session).collect { state ->
    when (state.connection) {
        LayoutWatchConnection.CONNECTED -> render(state)
        LayoutWatchConnection.DISCONNECTED -> showDisconnected(state.layout)
    }
}
```

Check `state.terminals` and `state.document` separately. `Loading` means the
first read has not completed. `Fresh` contains the last successful read,
including an empty terminal list or an absent document. `Failed` contains the
read error and the previous successful read, if any. Each source retries
failed reads with a delay that starts at 250 ms and caps at five seconds. It uses the previous document with the new terminal
list when only the terminal read succeeds. `state.layout` is null until both
sources have succeeded at least once. A successful absent document uses the
same label fallback as `load`.

The inventory includes retained finished terminals, like `load`. Filter for
`state == "live"` if you only need live terminals. The watcher refreshes
inventory after local terminal lifecycle, label, and title events. It is not a live feed of status, turn, size, or foreground
changes. The reads are not atomic. The document and the terminal list can
represent different points in time.

On session loss, the flow emits a disconnected state with any prior values,
then ends. Open a new session and start a new collection to reconnect. The
watcher does not replay events. Cancel the collection to close its event
subscription without closing the caller-owned session. If Core closes only
the event channel, the flow throws `SubscriptionEndedException` instead of
reporting that the session disconnected.

See [the App format pin](compatibility.md#herdr-app-layout-snapshots) for the
fixture sources and compatibility limits.

## Launching into an existing Space is not supported

Neither the snapshot nor the watcher can guard a later launch. A
`herdr.space` label does not require the Space to exist, and a `doc.set`
revision check cannot guard `terminal.run`. See the [upstream placement audit
and acceptance checklist](decisions/herdr-app-existing-space-launch.md).
