# Piped terminal read

At Core commit `d21484342a1431b018f41e753b328ad049983649`, [`m1.rs::read_prints_plain_text_even_when_piped`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/tests/m1.rs#L153-L160) starts a live shell and expects piped `hc read` stdout to start with `say "hi"\nsecond\n`. The pinned file SHA-256 is `830d5befc04566417130d0b14b1a8953e510714c4d1807b9be4caf03f8027792`. [`cli.rs`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/cli.rs#L482-L486) obtains the `terminal.read` result and uses its `text` field for human output.

The [partial mapping](../../scripts/conformance/official-evidence.json) cites the mandatory `PinnedCoreTerminalOperationsTest.readReturnsScreenAndHistory`. It checks that a typed live screen read returns the expected ordered lines 17 through 20. This overlaps the upstream content assertion, but uses a different transcript. It does not check the literal double quotes or the upstream trailing newline. The upstream assertion that a pipe receives human text rather than JSON belongs to CLI output selection and rendering, not the SDK. The witness does not exercise a pipe or CLI output. No new SDK witness is needed for the ordered multiline content overlap.

## Verification

The root conformance report tests passed. With Nix JDK 17 and default SIGHUP, the official archive was freshly verified against SHA-256 `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`. Gradle `check` and `jvmCoreTest`, the gate self-test, and the strict JUnit gate passed.

```sh
python3 scripts/conformance/test_report.py
env --default-signal=HUP nix develop --command bash -c 'set -e
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

Removing the cited test identity from a copy of the JUnit XML made the strict gate reject the missing identity. The PR #28 reporter at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` reports that identity as missing for this case. The stock reporter exits 2 with `inventory SHA-256 mismatch`. Calling its `report` function with the current inventory SHA-256 `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` changes this Core case from `unmapped` to `partial`, with its cited test passed. No other Core case changes. This diagnostic is not a release pass.
