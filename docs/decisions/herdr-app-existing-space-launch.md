# Launch into an existing Herdr App Space

**Blocked by the upstream contract.** No audited Core or Herdr App version offers
a supported cross-client operation that rejects a missing or stale Space before
starting a terminal. [Issue #226](https://github.com/yDog-1/herdr-kt/issues/226)
tracks the missing guarantee.

## Audited versions

Core v0.1.23 and App v0.1.21 were the latest upstream tags when checked on
2026-12-25. The newer source revisions below are not new release tags.

| Revision | What it guarantees |
| --- | --- |
| Core v0.1.23, [`d214843`](https://github.com/herdrdev/herdr-core/tree/d21484342a1431b018f41e753b328ad049983649) | [`terminal.run`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/hc.openrpc.json#L1776-L2006) accepts a working directory and labels, but no Space or layout revision precondition. Core [records the labels and spawns](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/api/run.rs#L127-L175) without checking the layout. |
| Core source [`b7a5ad1`](https://github.com/herdrdev/herdr-core/tree/b7a5ad18f4c96ed49d1242d7aa43dc07abfde70e) | The [schema](https://github.com/herdrdev/herdr-core/blob/b7a5ad18f4c96ed49d1242d7aa43dc07abfde70e/schema/hc.openrpc.json#L2812-L3050) and [spawn path](https://github.com/herdrdev/herdr-core/blob/b7a5ad18f4c96ed49d1242d7aa43dc07abfde70e/crates/herdr-core/src/api/run.rs#L153-L205) still have no placement precondition. |
| App v0.1.21, [`4e6c8b3`](https://github.com/herdrdev/herdr-app/tree/4e6c8b3b3a146925aeae9069d4c06d328c2c44a1) | [`tab.new` checks the window's own model](https://github.com/herdrdev/herdr-app/blob/4e6c8b3b3a146925aeae9069d4c06d328c2c44a1/src/window.rs#L2944-L2958). The [Core request carries labels](https://github.com/herdrdev/herdr-app/blob/4e6c8b3b3a146925aeae9069d4c06d328c2c44a1/src/window.rs#L2874-L2891), not a condition on the shared layout. |
| App source [`3178841`](https://github.com/herdrdev/herdr-app/tree/3178841720b12451d9a09e21ec2a09a6b5279776) | [`tab.new`](https://github.com/herdrdev/herdr-app/blob/3178841720b12451d9a09e21ec2a09a6b5279776/docs/commands.md#L61) requires [an open window](https://github.com/herdrdev/herdr-app/blob/3178841720b12451d9a09e21ec2a09a6b5279776/docs/commands.md#L5-L12). It [checks the window model before launch](https://github.com/herdrdev/herdr-app/blob/3178841720b12451d9a09e21ec2a09a6b5279776/src/window.rs#L3141-L3156) and [checks again after Core starts the terminal](https://github.com/herdrdev/herdr-app/blob/3178841720b12451d9a09e21ec2a09a6b5279776/src/window.rs#L2963-L3065). An attempt to kill an unplaced terminal cannot undo the spawn. |

Another client can delete the target or change its placement between a layout
read and the spawn. Neither [the layout snapshot nor the watcher](../herdr-app-layout.md)
locks the layout. Core treats the document as opaque JSON. The
[`doc.set` revision check](https://github.com/herdrdev/herdr-core/blob/b7a5ad18f4c96ed49d1242d7aa43dc07abfde70e/schema/README.md#L226-L238)
only guards the document write. Even a documented external-write contract from
[herdr-app #1800](https://github.com/herdrdev/herdr-app/issues/1800) would not
guard a separate launch. Core advertises no capability for this guarantee in
the audited revisions.

## Observed behavior on the pinned Core

Use the checksum-verified Linux x86-64 v0.1.23 binary from
[`upstream.lock`](../../upstream.lock). Run in a disposable Core with a
dedicated `HC_SESSION`, temporary HOME and XDG directories, and an isolated
network namespace. Do not run this against a live App document.

1. Confirm `terminal.list` with `all: true` is empty. Use `doc.set` with
   `name: "herdr-app"`, `version: 0`, and this `value`:

   ```json
   {"spaces": [{"id": "survivor", "name": "Survivor", "tabs": []},
               {"id": "target", "name": "Target", "tabs": []}]}
   ```

2. Read revision 1 with `doc.get`. On a separate connection, remove the
   second `spaces` entry and write the document with `doc.set` and
   `version: 1`. Confirm revision 2 contains only `survivor`.
3. Call `terminal.run` with the absolute path to `sleep` and `"60"` as
   `argv`, a temporary `cwd`,
   `wait: false`, and `labels: {"herdr.space": "target"}`. Use separate
   `hc connect` calls to inspect `terminal.get`, `terminal.list`, and `doc.get`.
   Kill the terminal and stop the isolated Core when finished.

The launch returned `t1` in state `live`. The inventory went from zero
terminals to one, and `terminal.get` returned the requested directory and
the deleted Space's label. Without an App running, the document stayed at
revision 2 with only `survivor`. This reproduces the
[Kelpi Core-only result](https://github.com/yDog-1/kelpi/issues/165#issuecomment-8065247665):
the deletion occurred after the preflight read and completed before launch.
It did not overlap the spawn.

The earlier [Kelpi desktop run](https://github.com/yDog-1/kelpi/blob/1cc06e155d4ca0dc57b0e8d607b2b4b384fd4a5b/docs/evidence/w02/README.md)
observed App v0.1.21 adopt the launched terminal and recreate a Space with
the deleted ID. The [pinned adoption code](https://github.com/herdrdev/herdr-app/blob/4e6c8b3b3a146925aeae9069d4c06d328c2c44a1/src/window.rs#L6082-L6097)
can create a missing Space from a label. The local run did not replay the
desktop case or test a lost reply.

## SDK consequence

Do not add label-only placement, a separate preflight check, raw document
mutation, or a default-Space fallback as an SDK launch helper. Keep
[Kelpi #167](https://github.com/yDog-1/kelpi/issues/167) blocked. Shared
Space creation and editing ([Kelpi #168](https://github.com/yDog-1/kelpi/issues/168))
need their own upstream write contract and are out of scope.

Once upstream exposes a versioned, detectable operation that validates
placement at execution time, use the [acceptance checklist](../progress/herdr-app-space-launch.md)
before adding a typed API. A lost acknowledgement is an unknown outcome,
not a rejection, and does not justify a retry.
