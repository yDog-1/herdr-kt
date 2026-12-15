# Pinned M3 status and snapshot evidence

Core commit `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/m3.rs`:

- `status_words_and_turns_are_kept_exactly_and_reset_on_exit` has a typed `terminal.get` witness in `PinnedCoreOfficialM3StatusProofTest.typedStatusKeepsWordsAndTurnsAndResetsOnExit`. The existing `PinnedCoreEventsContractTest.statusWordsAndTurnsAreKeptExactlyAndResetOnExit` checks raw JSON separately. The official evidence maps the typed witness, not the raw test.
- `events_arrive_in_order_after_a_snapshot` maps to `PinnedCoreOfficialM3SnapshotOrderTest.typedEventsFollowTheExistingTerminalSnapshotInOrder`. The plain subscription snapshots exactly one live terminal before the target exists. It then receives `created`, `labels`, working `status`, done `status`, `turn`, the exit `status` reset, `finished`, and `removed`. Each event names the target and has a sequence strictly above the snapshot or previous event. As in the pinned case, foreground events and heartbeats are outside this assertion.

- `framed_subscribers_get_events_on_their_own_channel` maps to two witnesses. The public SDK test `PinnedCoreFramedEventDeliveryTest.deliversTypedLifecycleEventsAroundAStatusCall` receives typed created and finished events for the target and calls `server.status` between them. The raw test `PinnedCoreSessionContractTest.framedSubscriberGetsEventsOnItsOwnChannel` reads those notifications from DATA frames on the returned non-control channel. The upstream test accumulates DATA from the returned channel until it contains `finished`, then checks for the target and `created`. The raw test establishes the wire channel observation; the typed test establishes public SDK delivery. Neither is described as proving the other's boundary.

The target reports working, reports done, and exits only when the test creates each stage's file. The test advances after observing the typed notification, not after a fixed delay. `crates/herdr-core/src/viewers.rs::status_changed` emits the done status before the turn. `crates/herdr-core/src/runtime.rs::record_finish` emits the status reset before `finished`. As a negative control, expecting `TurnEvent` before the done status failed with actual `StatusEvent` against the official binary.

## New viewer and OSC 7501 query

`a_new_viewer_sees_the_status_and_7501_questions_are_answered_once` is partially mapped to `PinnedCoreOfficialM3StatusProofTest.newViewerReceivesExistingRootAndNamedStatus`. Core commit `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/m3.rs:172-193`, checks the root blocked question, the named job report, one answer to the program, and suppression of the raw query to the viewer.

The test collects public viewer DATA across frames until it sees both initial reports. After the viewer attaches, the program sends the query and reads its PTY input for one second. The program prints the actual input as hex. The test finds one answer prefix in that input and no raw query in viewer DATA through the completion marker. Both data collection and the session have limits.

The witness does not cover answers or viewer traffic after those bounds. It checks raw status bytes and a response prefix, not terminal rendering, decoded screen contents, or the exact complete answer. It does not run Herdr App or establish App response tagging. The evidence mapping remains partial.

Run the focused witness with:

```sh
nix develop -c python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon --tests '*PinnedCoreOfficialM3StatusProofTest.newViewerReceivesExistingRootAndNamedStatus'
```

## Verification

For the new-viewer witness, the Nix JDK 17 run with default SIGHUP passed the canonical preflight, fresh `check` and `jvmCoreTest`, and the strict XML gate. The Core archive SHA-256 was `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`. The witness appeared once and passed in the fresh XML. The unmodified PR #28 reporter at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exited 2 with `inventory SHA-256 mismatch`. Calling its unchanged `report` function with inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and the same fresh XML compared all 702 rows. Only this case changed, from `unmapped` at `b9dc4620` to `partial`; other cases remain unchanged. The official Rust test was not run.

The official Linux x86-64 binary passed `python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon --rerun-tasks`. Gradle `check` and the required report gate also passed. Run the report gate with `python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest`.

The unmodified PR #28 reporter at `07f6910a` exits `2` with `inventory SHA-256 mismatch`. Its expected digest predates the annotation change in `8e93e6cf`. For a diagnostic comparison, call that reporter's `report(inventory, mapping, results, digest=...)` with the checked-in inventory's exact SHA-256, `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e`. Use the same pinned-suite JUnit results for both mappings. The case is `unmapped` with the `d666f306` mapping and `passed` with this mapping. The overall diagnostic still has unmapped cases, equivalent to CLI exit `1`. The inventory and reporter gate are unchanged.

For the framed case, a fresh pinned Core run of `./gradlew check jvmCoreTest --no-daemon --rerun-tasks` passed, as did `jvm_core_gate.py`. The exact PR #28 reporter again rejected the inventory with exit `2`. With the current inventory digest supplied to `report`, the framed case changed from `unmapped` at `3e50a670` to `passed` with this mapping. Both witnesses passed in the same JUnit results. The overall diagnostic remains exit `1` because other cases are unmapped.
