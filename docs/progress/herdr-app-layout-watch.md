# Herdr App layout watcher (#222)

This checklist covers the optional [App compatibility layer](../herdr-app-layout.md#watch-the-local-inventory-and-layout), not Core conformance. The watcher uses the [event and document contract in Core v0.1.23 `schema/README.md`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#L116-L219) and the [existing pinned App format](../compatibility.md#herdr-app-layout-snapshots).

- [x] **APP-222-01** Subscribe before reading. Coalesce invalidations separately for the inventory and the document. Read both sources after `missed`. Ignore idle heartbeats.
  - `HerdrAppLayoutWatchTest` checks invalidation during initial and later reads, coalescing, `missed`, and idle request counts.
- [x] **APP-222-02** Distinguish loading, a successful empty inventory, a successful absent document, and failed reads. Resolve retained data against the latest successful read of the other source.
  - `HerdrAppLayoutWatchTest` covers source-specific failures, retention, retry, an empty inventory, and label fallback.
- [x] **APP-222-03** End on disconnect with the last known state. Start fresh on a new session. On cancellation, release the subscription and preserve the caller's session.
  - `HerdrAppLayoutWatchTest` checks disconnect, a new collection, and cancellation. `HerdrSessionLifecycleTest.cancellingDuringARequestWriteLeavesTheSharedSessionUsable` fails on the old request-write path because it closes the session, and passes when a started write can finish under its original deadline.
  - `EventSubscriptionTerminationTest` checks both late subscribe replies and cancellation after routing but before `Events.subscribe` can return its handle. The new cancellation regression reproduced a missing `CLOSE` before the fix. It now verifies `CLOSE` and a successful RPC on the same connection. `ChannelRoutingTest.detachDeadlineAlsoBoundsTheCloseFrameWrite` covers the detach deadline.
- [x] **APP-222-04** Verify terminal and document changes against the official pinned Core binary without mutating the document from the watcher.
  - `HerdrAppLayoutWatchCoreInteropTest` checks terminal creation, finish, and removal, plus a document rename and move. A separate session checks the stored revision and value. The watcher sent no mutation RPCs. With a 100 ms Core heartbeat interval, the watcher sent zero subscription, list, and document RPCs over 500 ms of idle time.

Run on JVM with JDK 17:

```sh
./gradlew jvmTest --tests '*HerdrAppLayoutWatchTest' --tests '*HerdrSessionLifecycleTest' \
  --tests '*EventSubscriptionTerminationTest'
python3 scripts/build-03/with_pinned_core.py -- \
  ./gradlew jvmCoreTest --tests '*HerdrAppLayoutWatchCoreInteropTest'
```

The live test first failed against the API stub, then passed against the implementation on Linux x86-64. Forced `missed`, read errors, and reconnect were verified with a scripted peer, not against live Core. The watcher has not been exercised on Android or in Kelpi. Remote machines and reconnect policy are out of scope.
