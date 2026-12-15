# Legacy observers and resize paints

At Core `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/m2.rs::legacy_observers_do_not_receive_unsolicited_resize_paints` covers the legacy observer behavior. `PinnedCoreAttachContractTest.legacyObserversDoNotReceiveUnsolicitedResizePaints` uses the fixture's raw framed connection, not an SDK session. It omits `resize_notifications`, drains the initial paint, confirms the active viewer changes the terminal grid to 60 by 20, and checks that no observer frame arrives for 200 ms. Subsequent input produces live output on the observer, proving that it remains connected. This is a wire-level witness, not a terminal-rendering or CLI claim.

## Verification

From the repository root, with Nix JDK 17 and default SIGHUP:

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks -Dorg.gradle.jvmargs=-Xmx3g -Pkotlin.daemon.jvmargs=-Xmx3g
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

The preflight, fresh `check` and `jvmCoreTest`, and strict gate passed. The Core archive SHA-256 was verified as `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`. Removing only this testcase from a copy of the JUnit reports made the gate reject its exact missing identity.

The stock PR #28 official reporter at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exits 2 with `inventory SHA-256 mismatch`. A diagnostic call to its unchanged `report` function with the current inventory digest changes only this case from `unmapped` to `passed`. This is not release conformance, and the official Rust test was not run.
