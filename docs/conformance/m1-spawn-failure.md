# Terminal spawn failure

At Core commit `d21484342a1431b018f41e753b328ad049983649`, [`spawn_failure_is_reported_and_leaves_nothing_running`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/tests/m1.rs#L229-L236) runs a missing program in a fresh session. The CLI reports `spawn_failed` and exits with status 1. `hc ls --all` then reports zero terminals.

`PinnedCoreTerminalOperationsTest.spawnFailureLeavesNoTerminalBehind` uses a fresh isolated Core fixture and calls the public typed bindings over plain `HerdrSession`. It sends `TerminalRunRpc.run` with `wait: false`, matching `hc run --bg`. It checks that `RpcException` preserves `data.kind: spawn_failed` and the OpenRPC code `-32000`. It then calls `TerminalListRpc.list` with `all: true` and checks that the typed `terminals` list is empty, including finished records.

The [official evidence mapping](../../scripts/conformance/official-evidence.json) excludes the one-shot CLI exit statuses and CLI JSON formatting on stderr and stdout. It covers all SDK assertions for this case, not all of `terminal.run`. The base had no mapping for this case. Its mandatory `PinnedCoreAttachContractTest.spawnFailureLeavesNoTerminalBehind` sends raw JSON and remains a separate wire test. The pinned Rust test was not run.

## Verification

Use JDK 17, the checksum-verified official Linux x86-64 Core, and the default SIGHUP disposition.

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  java -version
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

Gradle `check`, `jvmCoreTest`, and the strict JUnit gate passed. Removing only the new typed test from a copy of the Core XML made the strict gate reject the report for the missing required test. The raw test was still present.

The stock PR #28 `official_report.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` still exits `2` with `inventory SHA-256 mismatch`. For the diagnostic, call the unchanged reporter's `report(inventory, mapping, results, digest=...)` with the full inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and only `build/test-results/jvmCoreTest` as JUnit input. Compare the `Core:` cases with those from the mapping at `e5c93b58` on the same XML. Only this case changes from `unmapped` to `passed`. The diagnostic reports it as `missing` if the typed test is removed from the XML. Other cases remain unmapped, so the diagnostic does not establish release conformance. The inventory, pins, and gate logic are unchanged.
