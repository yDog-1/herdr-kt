# Herdr App layout reader (#218)

This checklist covers the optional App compatibility layer, not Core conformance.
Use the [scope extension](../spec/scope.md#optional-application-compatibility) and
the [pinned fixture sources](../compatibility.md#herdr-app-layout-snapshots).

- [x] **APP-218-01** Resolve ordered spaces, tabs, and pane trees from the shared document. Retain empty tabs, mod panes, and unresolved terminal references.
  - `HerdrAppLayoutTest.documentPlacementAndFloatingPreserveIdentity` checks the source order, nested containers, and distinct pane and terminal IDs.
- [x] **APP-218-02** Resolve label fallback, conflicts, and unplaced terminals. Keep unknown or damaged entries from hiding valid siblings.
  - `HerdrAppLayoutTest` covers conflicting labels, a missing or unsupported document, damaged fields, unknown nodes, and the depth limit.
- [x] **APP-218-03** Load only with the two read RPCs. Check machine scope, propagate RPC errors, and demonstrate grouped output using the [sample](../herdr-app-layout.md).
  - `HerdrAppLayoutLoaderTest` checks the exact read calls, names and IDs for local and remote machines, a document tombstone, and the original RPC errors.

Run the fixture and wire tests on JVM with JDK 17:

```sh
./gradlew jvmTest --tests '*HerdrAppLayoutTest' --tests '*HerdrAppLayoutLoaderTest'
```

The fixtures model Herdr App `v0.1.21` at
`4e6c8b3b3a146925aeae9069d4c06d328c2c44a1`. The loader tests exercise
the SDK's outbound requests. They do not establish that Core performs no
internal housekeeping.
