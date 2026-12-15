# Interrupt outcomes

At Core commit `d21484342a1431b018f41e753b328ad049983649`, [`interrupt_reports_what_it_observed`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/tests/m4.rs#L420-L449) checks stopped, still-working, exited, and unknown outcomes, plus a finished send error. The pinned file SHA-256 is `63e98543c5e63795689da7a308b6f5fd0e579b45ce786bdbca07b76fe6fd690f`.

The [partial mapping](../../scripts/conformance/official-evidence.json) cites three separate mandatory typed `PinnedCoreTerminalInterruptOutcomesTest` cases. They overlap the status-reporting stopped and still-working outcomes and the unknown outcome for a live program without status. The stopped case also checks `esc`. The witnesses do not establish the exited outcome, finished send error, interactive shell behavior, CLI behavior, OS signals, or the official timeout timing.

## Verification

A fresh Nix JDK 17 run with default SIGHUP passed `check`, `jvmCoreTest`, and the strict XML gate through the checksum-pinned Core archive:

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

For each of the three cited cases, removing that exact physical testcase from a separate copy of the fresh XML made the strict gate exit 1 and name the missing identity. The original XML was unchanged.

The unchanged PR #28 `official_report.py` and `junit.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` reject the current inventory with exit 2 and `inventory SHA-256 mismatch`. Calling the unchanged `report` function with the explicit current inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` processed 702 rows. Comparing the base and updated mappings against the same fresh XML changed only this case, from `unmapped` to `partial`. This diagnostic is not a release pass. The official Rust case was not run.
