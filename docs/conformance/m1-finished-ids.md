# Finished terminals after a server stop

At Core commit `d21484342a1431b018f41e753b328ad049983649`, [`finished_terminals_and_ids_survive_server_stop`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/tests/m1.rs#L422-L436) checks a plain stop followed by a connection to a replacement Core in the same isolated session. It does not exercise `server.restart`, `keep`, or holder recovery.

| Pinned result | Required typed SDK witness |
| --- | --- |
| `server.stop` succeeds. After reconnect, the previously live terminal reports `finished` with reason `server_stop`. | `PinnedCoreServerRpcContractTest.stopAcknowledgesCallerAndClosesBothConnections` already checks the stop acknowledgment, the different Core PID, and the typed `terminal.get` fields. |
| The terminal that finished before stop still reads `bye`. The next run after two prior runs returns `t3`. | `PinnedCoreServerRpcContractTest.readsFinishedOutputAndGetsNextTerminalIdAfterStop` waits for the first run to end, starts the second, then stops Core and waits for the caller transport to exit. After reconnect, it checks `terminal.read` with 100 lines of history and the address from `terminal.run`. |

Both tests leave the replacement Core to `PinnedCoreFixture.close()`, which stops it. The existing `PinnedCoreSessionContractTest.finishedTerminalsAndIdsSurviveServerStop` remains a separate raw witness. Its raw reconnect resets the fixture's stop flag so the fixture also stops that replacement.

The [official evidence mapping](../../scripts/conformance/official-evidence.json) records individual exclusions for CLI exit status, CLI `--json` stdout formatting, and the OS liveness check on the stopped program's PID. The raw test checks process exit, but the SDK does not manage that process. The pinned Rust test was not run.

## Verification

Run with Nix JDK 17 and the checksum-verified official Linux x86-64 binary. Keep SIGHUP at its default disposition so the channel close test receives signal 1 rather than signal 15.

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  java -version
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

Gradle `check`, `jvmCoreTest`, and the strict JUnit gate passed. Both typed witness IDs are required in `scripts/build-03/jvm_core_required.tsv`. Removing only the new test case from a copy of the Core XML made the strict gate reject the report for a missing required ID.

The stock PR #28 `official_report.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` still exits `2` with `inventory SHA-256 mismatch`. A diagnostic call to its unchanged `report` function and `junit.py` used the current full inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and only `build/test-results/jvmCoreTest` as JUnit input. Compared with the mapping at `277975f3`, only this `Core:` case changed from `unmapped` to `passed`. Without the new witness in the XML, the diagnostic marked the case `missing`. This diagnostic is not a release pass. The inventory, pins, and gate logic are unchanged.
