# Kept machine removal

At Core `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/src/api.rs::machine_rm` removes the profile and saves the machine list. `crates/herdr-core/tests/machines.rs::a_machine_is_added_renamed_kept_and_forgotten` covers adding a kept machine, restarting, and removing it. It does not restart after removal.

`PinnedCoreMachineRemovePersistenceTest.removingKeptMachineSurvivesDaemonRestart` adds a non-temporary profile through typed RPC to an isolated fixture peer. It stops and starts the fixture daemon, verifies the profile is still listed, removes it through typed RPC, and verifies the list is empty after another daemon restart. The existing mandatory `PinnedCoreMachineRpcContractTest.machineRmForgetsRoutesButKeepsPeerTerminal` covers routes, the peer terminal, and unknown machines using a temporary profile. These are partial method witnesses, not a complete error or rollback inventory. No storage failure or rollback is claimed.

The official test also covers SSH target details and rename. This test uses an isolated `via` route and does not claim those assertions. No official Rust test was run.

## Verification

With Nix JDK 17 and default SIGHUP, `python3 scripts/build-03/test_jvm_core_gate.py`, a fresh `python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks -Dorg.gradle.jvmargs=-Xmx3g -Pkotlin.daemon.jvmargs=-Xmx3g`, and `python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest` passed. The Core archive SHA-256 was `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`.

Removing each of the two mandatory identities separately from copies of the JUnit reports caused the gate to reject the corresponding missing identity. The Core-only RPC reporter read the actual reports and recorded both witnesses as passed with `machine.rm` still partial. Its overall exit status was 1 because other method coverage is not complete.
