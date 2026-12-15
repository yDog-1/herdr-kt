# Pinned M3 slow plain subscriber

Core commit `d21484342a1431b018f41e753b328ad049983649`, [`crates/herdr-core/tests/m3.rs::a_subscriber_that_falls_behind_gets_missed_and_a_snapshot`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/tests/m3.rs#L105-L134), is the reference. The file SHA-256 is `688e8159969d4445b67597afe91d07d0c0c6e14eaf26b3495ef05ed69b64e1f2`.

| Pinned assertion | Typed SDK witness |
| --- | --- |
| Lines 123–131 require `missed` by the time the subscriber sees `done`, with the first `missed` sequence greater than `PLAIN_QUEUE`. | `PinnedCoreM3SlowSubscriberTest.plainSubscriberRecoversFromCoreMissedAndReceivesHeartbeat` requires a typed `MissedNotification` by convergence and checks its first sequence against the pinned bound of 1024. It also checks that `EventSubscription.snapshot` is replaced with the received snapshot and that the snapshot names the target terminal. |
| Lines 121–128 accept the final `done` state in either an event or a `missed` snapshot. | The test accepts `done` for the target terminal from a typed `StatusEvent` or a terminal in the received recovery snapshot. It does not require the first recovery snapshot to be final. |
| Lines 132–133 require the next heartbeat sequence to be at least the sequence that carried `done`. | The test checks the first typed `HeartbeatNotification` after `done`, without skipping a heartbeat whose sequence is too low. |

Like lines 107–118, the test sets `HC_HEARTBEAT_MS=100`, waits for `done` through a separate control connection, and alternates progress within `working` before sending one `done` report. The fixture starts a dedicated local Core and keeps the child in its scratch directory. The read gate waits for the subscriber to stop issuing underlying `hc connect` reads before starting the flood, then delegates unchanged bytes after release. It does not pause just the event consumer or manufacture a notification. The pinned Core defines the queue bound in [`events.rs:14`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/events.rs#L14) and marks a full queue as behind in [`events.rs:229–235`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/events.rs#L229-L235). Then [`server.rs:316–319`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/server.rs#L316-L319) sends the replacement snapshot. The SDK queue is sized for the test burst. Its own overflow ends the session and cannot satisfy the `MissedNotification` assertion.

This evidence covers the local plain path. The deadlines bound the test, not the time at which Core must report `missed` or issue a heartbeat. The upstream assertion compares sequences, not wall-clock latency.

## Label-filtered recovery

The same test now pauses two plain SDK subscriptions during one flood. One subscription selects the flood terminal by label. The other is unfiltered and also sees a second live terminal without that label. Each subscription must receive an actual `MissedNotification` and expose its decoded snapshot as `EventSubscription.snapshot`. Every recovery snapshot read through `done` must name both terminals on the unfiltered path and only the flood terminal on the filtered path. Removing the subscription label filter made the filtered assertion fail with `[t1, t2]` instead of `[t2]`.

The pinned [`Core::missed_line`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/events.rs#L276-L278) takes the subscriber's filter. [`Core::snapshot`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/events.rs#L117-L130) uses that filter to select terminal records. The [wire evidence](../../scripts/conformance/wire-evidence.json) registers this local plain label scope separately from the document refetch witness below. This label witness does not cover framed gaps or remote invalidation. The SDK replaces terminal snapshots on `missed` but does not refetch documents. The pinned [document contract](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#L209-L219) requires the caller to use `doc.get`. A caller with a plain subscription needs another connection for that RPC.

## Manual document refetch after a gap

The label-filtered plain subscription also names `gap-doc`. The test reads the initial typed value, pauses the subscription during the terminal flood, and commits a new document value before releasing the reader. After observing typed `MissedNotification` recovery, it calls typed `doc.get` on the separate control connection and checks the committed value and version. This is a caller-initiated refetch, not an automatic SDK guarantee. The witness covers a local combined label and document filter, not document-only filtering, raw delivery, framed recovery, or remote invalidation.

The fresh checksum-pinned Nix JDK 17 run passed `check`, `jvmCoreTest`, and the strict XML gate with default SIGHUP. Removing the exact witness XML from a copy made the gate reject its missing identity. The unchanged PR #28 wire and RPC reporters at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` read the fresh XML and the current ledgers. Both exited 1 because their inventories remain incomplete; neither reported missing mapped evidence. The new scoped wire entry passed.

## Verification

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  java -version
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

The fresh checksum-pinned run passed Gradle `check`, `jvmCoreTest`, and the strict XML gate under Nix JDK 17. The typed witness and `PinnedCoreEventsContractTest.slowSubscriberGetsMissedAndAFreshSnapshot` each passed once in the fresh Core XML. The stock PR #28 `wire_report.py` and `junit.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` read that same XML. Only `event.gap.plain-label-filtered-snapshot` was added and passed. Both manifests still report the same incomplete inventories and exit `1`.

For the original unfiltered witness, the strict gate rejected the report set when the test's XML was removed. A targeted negative run temporarily removed the SDK's assignment of the recovery snapshot. The test failed because Core sent a decoded terminal in `done`, but the SDK still exposed its initial empty snapshot. The assignment is unchanged.

For the original official mapping, the stock PR #28 `official_report.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exited `2` with `inventory SHA-256 mismatch`. Calling its unchanged `report` function with digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and only `build/test-results/jvmCoreTest` changed this case from `unmapped` on the base mapping to `passed` on the new mapping. No other case changed. The canonical inventory and pins are unchanged.
