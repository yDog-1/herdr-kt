# Pinned M3 slow plain subscriber

Core commit `d21484342a1431b018f41e753b328ad049983649`, [`crates/herdr-core/tests/m3.rs::a_subscriber_that_falls_behind_gets_missed_and_a_snapshot`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/tests/m3.rs#L105-L134), is the reference. The file SHA-256 is `688e8159969d4445b67597afe91d07d0c0c6e14eaf26b3495ef05ed69b64e1f2`.

| Pinned assertion | Typed SDK witness |
| --- | --- |
| Lines 123–131 require `missed` by the time the subscriber sees `done`, with the first `missed` sequence greater than `PLAIN_QUEUE`. | `PinnedCoreM3SlowSubscriberTest.plainSubscriberRecoversFromCoreMissedAndReceivesHeartbeat` requires a typed `MissedNotification` by convergence and checks its first sequence against the pinned bound of 1024. It also checks that `EventSubscription.snapshot` is replaced with the received snapshot and that the snapshot names the target terminal. |
| Lines 121–128 accept the final `done` state in either an event or a `missed` snapshot. | The test accepts `done` for the target terminal from a typed `StatusEvent` or a terminal in the received recovery snapshot. It does not require the first recovery snapshot to be final. |
| Lines 132–133 require the next heartbeat sequence to be at least the sequence that carried `done`. | The test checks the first typed `HeartbeatNotification` after `done`, without skipping a heartbeat whose sequence is too low. |

Like lines 107–118, the test sets `HC_HEARTBEAT_MS=100`, waits for `done` through a separate control connection, and alternates progress within `working` before sending one `done` report. The fixture starts a dedicated local Core and keeps the child in its scratch directory. The read gate waits for the subscriber to stop issuing underlying `hc connect` reads before starting the flood, then delegates unchanged bytes after release. It does not pause just the event consumer or manufacture a notification. The pinned Core defines the queue bound in [`events.rs:14`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/events.rs#L14) and marks a full queue as behind in [`events.rs:229–235`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/events.rs#L229-L235). Then [`server.rs:316–319`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/server.rs#L316-L319) sends the replacement snapshot. The SDK queue is sized for the test burst. Its own overflow ends the session and cannot satisfy the `MissedNotification` assertion.

This evidence covers the local plain path. The deadlines bound the test, not the time at which Core must report `missed` or issue a heartbeat. The upstream assertion compares sequences, not wall-clock latency.

## Verification

```sh
nix develop --command bash -c 'set -e
  java -version
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

The checksum-pinned run passed Gradle `check`, `jvmCoreTest`, and the strict XML gate under Nix JDK 17. The strict gate rejected the report set when this test's XML was removed.

A targeted negative run temporarily removed the SDK's assignment of the recovery snapshot. The test failed because Core sent a decoded terminal in `done`, but the SDK still exposed its initial empty snapshot. The assignment is unchanged.

The stock PR #28 reporter at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exited `2` with `inventory SHA-256 mismatch`. Calling its unchanged `report` function with digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and only `build/test-results/jvmCoreTest` changed this case from `unmapped` on the base mapping to `passed` on the new mapping. No other case changed. The canonical inventory and pins are unchanged.
