# Core identity across a stop

At Core commit `d21484342a1431b018f41e753b328ad049983649`, [`autostarts_and_keeps_its_identity_across_restarts`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/tests/m0.rs) checks a 32-character Core ID, a nonempty name, stop, process exit, socket removal, and a replacement with the same ID and a different PID. The pinned file SHA-256 is `823aac74e7c69ba119c97a2585dc4f58ea7fe2ccf32caf9e435af1cbe957df86`.

`PinnedCoreServerRpcContractTest.coreIdentitySurvivesStopAndFixtureManagedRestart` uses an isolated fixture and typed SDK calls. It checks the ID length and name, acknowledges `server.stop`, waits for the connection to exit, and compares the replacement's Core ID and PID with the original. The fixture owns both Core instances and their temporary state. This is Core identity, not the saved terminal IDs checked by `readsFinishedOutputAndGetsNextTerminalIdAfterStop` and `PinnedCoreSessionContractTest.finishedTerminalsAndIdsSurviveServerStop`.

The [mapping](../../scripts/conformance/official-evidence.json) remains partial. The test does not exercise CLI status autostart, check old-process liveness, or inspect socket removal or disk contents. The [clone identity discrepancy](../decisions/core-info-clone-identity.md) remains open. The pinned Rust test was not run.

## Verification

From the repository root, with default SIGHUP and Nix JDK 17:

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  java -version
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks -Dorg.gradle.jvmargs=-Xmx3g -Pkotlin.daemon.jvmargs=-Xmx3g
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

The preflight, fresh Gradle `check`, `jvmCoreTest`, and strict gate passed. The official Core archive SHA-256 was `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`. Removing exactly the new witness from copied XML made the gate reject its missing required identity.

The unchanged PR #28 reporter at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exited 2 with `inventory SHA-256 mismatch`. A diagnostic call to its unchanged `report` function used the current inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and only the fresh `jvmCoreTest` XML. Across the canonical 702 cases, comparison with the base mapping changed only this Core case from `unmapped` to `partial`. The witness passed. Omitting it changed the case to `missing`. This diagnostic is not a release conformance result.
