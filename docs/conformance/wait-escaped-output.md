# Wait for escaped output

At Core commit `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/src/wait.rs::output_is_matched_without_escape_sequences` tests matching without escape sequences. The source file SHA-256 is `b393cd26fd8b0107e80ca6de223e2278a692e0d3521038d8f651e478f3021e13`.

`PinnedCoreTerminalWaitOutcomesTest.waitMatchesOutputSplitByEscapeSequences` launches an isolated local child that repeatedly emits `READY!` with a color escape between `REA` and `DY!`. The raw output never contains the contiguous needle. One typed `terminal.wait` returns the address, `ended=true`, and `reason=output`; a typed get confirms the child remains live. The RPC timeout and fixture deadline bound failure and the fixture cleans up the child.

This is a partial witness. Repeated output allows a later emission to satisfy the wait; it does not prove the waiter was registered before the first emission or exclude history. It does not claim private strip, byte, or parser parity or coverage of other escape forms.

## Verification

A focused negative run with `WRONG-NEEDLE` failed the `ended` assertion after the RPC timeout. Restoring `READY!` passed. With Nix JDK 17 and default SIGHUP, `with_pinned_core.py` verified Core archive SHA-256 `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`; fresh `check`, `jvmCoreTest`, and the strict gate passed:

```sh
env --default-signal=HUP nix develop --command bash -c 'python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks && python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

Removing exactly the new testcase from a copy of its JUnit XML caused the strict gate to exit 1 naming the missing identity. The unchanged `official_report.py` from `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exits 2 with `inventory SHA-256 mismatch`. Calling its `report` function with explicit inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` reports this case partial with its witness passed and zero missing cases on the canonical Core XML. On the omitted XML the case is missing. This diagnostic is not a release conformance result; the pinned Rust test was not run.
