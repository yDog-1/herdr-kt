# Local kill results for default and ignored HUP

At Core commit `d21484342a1431b018f41e753b328ad049983649`, [`m1.rs::kill_hangs_up_then_escalates`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/tests/m1.rs#L273-L286) checks two kill replies. The [CLI forwards the RPC result as JSON](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/cli.rs#L460-L465). `PinnedCoreTerminalRpcContractTest.killHangsUpThenEscalates` checks those fields through the public typed `TerminalKillRpc` instead.

| Pinned assertion | Kotlin result |
| --- | --- |
| Default HUP behavior: `state: finished`, `reason: killed`, `signal: SIGHUP`. | The matching address, `finished`, `OptionalNullable.Value("killed")`, and `OptionalNullable.Value(1)` on the pinned Linux binary. |
| Ignores HUP and TERM: `state: finished`, `signal: SIGKILL`. | The matching address, `finished`, `OptionalNullable.Value(9)`, and `OptionalNullable.Value("killed")`. |

The test starts only local, unkept programs inside `PinnedCoreFixture`. Its transport resets inherited ignored SIGHUP before starting Core. Each shell sets its signal dispositions, atomically creates a readiness directory in the isolated fixture, then replaces itself with a bounded `sleep`. The readiness directory replaces the upstream `read` poll for `ready`. The SDK session closes in `finally`, and the fixture stops Core and removes its temporary tree. No test logic signals a host PID.

The [official mapping](../../scripts/conformance/official-evidence.json) is full for this case. It excludes the CLI's argument parsing, process exit status, and `--json` stdout separately. It also distinguishes the reported signal from OS signal delivery or process-group reaping. The pinned test does not assert the intermediate signal sequence or the grace periods. The [RPC evidence](../../scripts/conformance/rpc-evidence.json) remains partial for `terminal.kill`. This test does not check keep behavior or restart guarantees.

## Verification

Run with Nix JDK 17 and the checksum-verified official Linux x86-64 Core archive:

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

Gradle `check`, `jvmCoreTest`, and the strict XML gate passed. A focused mutation that let the stubborn program accept TERM failed at the typed signal assertion with 15 instead of 9. The unchanged [required manifest](../../scripts/build-03/jvm_core_required.tsv) already names the exact test identity. The pinned Rust test was not run.

The stock PR #28 `official_report.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exits `2` with `inventory SHA-256 mismatch`. The diagnostic called that revision's unchanged `report` function with the current full inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e`. It used only the fresh `build/test-results/jvmCoreTest` XML for both mappings. Compared with the mapping at `15a331e6`, only this `Core:` case changed from `unmapped` to `passed`. The #89 kept-terminal case remained `passed`. Removing the exact kill witness from a copy of the Core XML made the strict gate reject the reports and the diagnostic mark the case `missing`. The diagnostic does not establish release conformance.
