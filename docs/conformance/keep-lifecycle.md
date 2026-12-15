# Kept terminal exit and kill

At Core commit `d21484342a1431b018f41e753b328ad049983649`, [`kept_terminals_close_only_on_exit_or_kill`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/tests/keep.rs#L5-L20) checks command results over one Core lifetime. It never opens a viewer or runs `ls`. It does not stop or restart Core, lose the holder, or exercise keep recovery.

| Pinned assertion | Typed RPC witness in `ChannelCoreInteropTest` |
| --- | --- |
| A kept command finishes with reason `exited`. | `keptProgramExitFinishesItsRecordAndClosesItsChannel` gates the exit until attach, then checks `terminal.get` for `finished`, `exited`, and code 3. |
| Keep turns on and off. After keep turns back on, explicit kill returns `killed`. | `keepTogglesLeaveTheChannelUsableUntilExplicitKill` checks `true`, `false`, and `true` for the same address. The typed kill reply names that address, state `finished`, and reason `killed`. |
| A kept run without a command leaves a shell record with `keep: true` and a numeric PID. | `keptRunWithoutArgvStartsALiveShell` omits `argv`. The typed record reports the isolated fixture's `/bin/sh`, state `live`, `keep: true`, and a positive PID. The test kills the shell through the SDK. |

The [official evidence mapping](../../scripts/conformance/official-evidence.json) excludes one-shot CLI flag parsing, command exit statuses, and `--json` stdout. The [pinned CLI](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/cli.rs#L407-L475) translates the commands to RPCs and shortens the background run reply. Kotlin uses the typed RPC results, not the CLI projection.

The list and CLOSE assertions are separate SDK evidence, not assertions in `keep.rs`. The default typed list hides and counts the exited kept record. The all-terminal list returns the same address as finished. On the framed connection, the kept exit yields `Closed` with reason `exited` and exit code 3. The other viewer still receives program output after the keep toggles, then receives `Closed` with reason `killed` and signal 1 after explicit kill. These assertions extend the [partial RPC evidence](../../scripts/conformance/rpc-evidence.json) and [partial CLOSE lifecycle evidence](../../scripts/conformance/wire-evidence.json). They do not make `terminal.keep` or `terminal.run` complete.

The earlier mandatory witnesses did not establish the same lifecycle. `PinnedCoreTerminalOperationsTest.keepTogglesTheSameRecordAndRejectsFinished` turns keep off before killing. `ChannelCoreInteropTest.exposesNormalExitMetadataOnThePinnedCore` and `endsTheChannelWithCoresCloseReasonOnThePinnedCore` exercise CLOSE for unkept programs. The raw `PinnedCoreLifecycleEventsContractTest.keepEventsFollowTheRecord` still checks the keep and finished notifications. The separate [`PinnedCoreTerminalRpcContractTest.killHangsUpThenEscalates`](m1-kill-escalation.md) checks the kill result for unkept programs.

Each test uses a fresh `PinnedCoreFixture` with its own session and temporary HOME and XDG directories. The SDK transport resets SIGHUP to its default. The fixture stops Core and removes the temporary tree after the SDK session closes. No test sends signals to a host PID or launches an unmanaged replacement Core.

## Verification

Run the checksum-verified official Linux x86-64 binary with Nix JDK 17:

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  java -version
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

Gradle `check`, `jvmCoreTest`, and the strict XML gate passed. All three typed identities are required in [`jvm_core_required.tsv`](../../scripts/build-03/jvm_core_required.tsv). Removing each new test separately from a copy of the Core XML made the strict gate reject the missing identity. The RPC report still marks `terminal.keep`, `terminal.kill`, `terminal.list`, and `terminal.run` partial. The pinned Rust test was not run.

The stock PR #28 `official_report.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` still exits `2` with `inventory SHA-256 mismatch`. A diagnostic called the unchanged `report` function with the current full inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and only `build/test-results/jvmCoreTest` as XML input. Compared with `4820fa94`, this was the only `Core:` case that changed, from `unmapped` to `passed`. Removing any one of its three witnesses made the case `missing`. The diagnostic is not a release pass. The inventory, pins, and report logic are unchanged.
