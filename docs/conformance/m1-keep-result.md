# Finished terminal result

At Core commit `d21484342a1431b018f41e753b328ad049983649`, [`runs_a_program_and_keeps_its_result_after_exit`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/tests/m1.rs#L175-L196) checks retention after the child exits in the same Core session. It does not restart Core or check on-disk persistence.

The [official evidence mapping](../../scripts/conformance/official-evidence.json) uses `PinnedCoreTerminalRpcContractTest.finishedRunKeepsItsResult`, the existing `jvmCoreTest` identity in the [Kotlin plan](../inventory/kotlin-b-plan.md). The witness now calls the public typed `terminal.run`, `terminal.get`, `terminal.read`, and `terminal.list` bindings. The first background run returns `t1`. After exit, the record keeps code `3`, reason `exited`, and the original `argv`, and a read still contains `hello`. The default list hides the record and counts it in `hiddenFinished`. The all-terminal list returns `t1` with its exit code. A second background run of `true` returns an address.

The mapping excludes the omitted `seen_ms` and `argv` fields in the piped `ls --all` row and the omitted `created_ms` in the piped `run --bg` reply. The CLI calls [`short`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/cli/output.rs#L146-L161) for these projections. Their omission is not part of the SDK contract.

## Verification

Gradle `check`, `jvmCoreTest`, and the strict JUnit gate passed with the checksum-verified official Linux x86-64 Core archive and Nix JDK 17. Keep SIGHUP at its default disposition so the unrelated channel close test receives signal 1 rather than signal 15.

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

The unmodified PR #28 `official_report.py` and `junit.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` use `build/test-results/jvmCoreTest`. The stock CLI exits `2` with `inventory SHA-256 mismatch`. Calling the same `report` function with the current inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and comparing only `Core:` cases changes this case from `unmapped` at `acb14521` to `passed`. No other Core case changes. Other unmapped cases remain, so this diagnostic is not a release pass. The inventory, pins, and gates are unchanged.
