# Machine rename alias evidence

At Core `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/machines.rs::a_machine_is_added_renamed_kept_and_forgotten` renames a connected machine, restarts the server, and checks the new name in the machine list. The file SHA-256 is `6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3`.

The [official evidence ledger](../../scripts/conformance/official-evidence.json) maps the existing required `PinnedCoreMachineRpcContractTest.machineRenameMovesRoutingAndPersistsAlias` as partial evidence. The typed RPC witness renames a connected machine and reconnects with the new alias after stopping and starting the daemon. It rejects the old alias. The witness uses a temporary `via` profile, whereas the upstream test uses a kept SSH profile and checks the machine list. The mapping does not claim the upstream add fields, CLI listing, removal, fake SSH, or real SSH. No official Rust test was run.

## Verification

A fresh run with Nix JDK 17 and default SIGHUP passed `check`, `jvmCoreTest`, and the strict XML gate. The pinned official Core archive SHA-256 was `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`.

```sh
env --default-signal=HUP nix develop --command bash -c 'python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks -Dorg.gradle.jvmargs=-Xmx3g -Pkotlin.daemon.jvmargs=-Xmx3g && python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

Removing the witness testcase from a copy of its JUnit XML made the strict gate exit 1 and report the exact missing class and test identity. The unmodified PR #28 `official_report.py` and `junit.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exit 2 in stock mode with `inventory SHA-256 mismatch`. Calling the unchanged `report` function with the current inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` enumerated 702 total cases. The target changed from unmapped to partial with the witness passed; no other Core status changed. The canonical report had zero missing Core cases. The omitted XML changed the target to missing. This diagnostic does not replace the stock reporter or establish release conformance.
