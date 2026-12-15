# Pinned M3 status and snapshot evidence

Core commit `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/m3.rs`:

- `status_words_and_turns_are_kept_exactly_and_reset_on_exit` has a typed `terminal.get` witness in `PinnedCoreOfficialM3StatusProofTest.typedStatusKeepsWordsAndTurnsAndResetsOnExit`. The existing `PinnedCoreEventsContractTest.statusWordsAndTurnsAreKeptExactlyAndResetOnExit` checks raw JSON separately. The official evidence maps the typed witness, not the raw test.
- `events_arrive_in_order_after_a_snapshot` maps to `PinnedCoreOfficialM3SnapshotOrderTest.typedEventsFollowTheExistingTerminalSnapshotInOrder`. The plain subscription snapshots exactly one live terminal before the target exists. It then receives `created`, `labels`, working `status`, done `status`, `turn`, the exit `status` reset, `finished`, and `removed`. Each event names the target and has a sequence strictly above the snapshot or previous event. As in the pinned case, foreground events and heartbeats are outside this assertion.

The target reports working, reports done, and exits only when the test creates each stage's file. The test advances after observing the typed notification, not after a fixed delay. `crates/herdr-core/src/viewers.rs::status_changed` emits the done status before the turn. `crates/herdr-core/src/runtime.rs::record_finish` emits the status reset before `finished`. As a negative control, expecting `TurnEvent` before the done status failed with actual `StatusEvent` against the official binary.

## Verification

The official Linux x86-64 binary passed `python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon --rerun-tasks`. Gradle `check` and the required report gate also passed. Run the report gate with `python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest`.

The unmodified PR #28 reporter at `07f6910a` exits `2` with `inventory SHA-256 mismatch`. Its expected digest predates the annotation change in `8e93e6cf`. For a diagnostic comparison, call that reporter's `report(inventory, mapping, results, digest=...)` with the checked-in inventory's exact SHA-256, `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e`. Use the same pinned-suite JUnit results for both mappings. The case is `unmapped` with the `d666f306` mapping and `passed` with this mapping. The overall diagnostic still has unmapped cases, equivalent to CLI exit `1`. The inventory and reporter gate are unchanged.
