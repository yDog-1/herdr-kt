# Typed terminal.run outcomes

Against Core `d21484342a1431b018f41e753b328ad049983649`, the required typed tests in the RPC ledger cover spawn failure, live-name uniqueness and invalid names, initial size and display, kept runs, and a completed waited run. The existing finished-run witness checks its result through `terminal.get`; it does not set `keep`. The raw spawn-failure witness is separate and is not cited as typed evidence.

`PinnedCoreRunExecSdkInteropTest.waitedRunTimeoutLeavesProgramLive` adds a distinct typed outcome. A fixture-owned `cat` receives a waited run with a 0.1-second timeout. The SDK decodes `ended: false` and `reason: timeout`, and a typed `terminal.get` still reports the terminal live. The test has a ten-second deadline and the fixture owns cleanup. This is SDK RPC evidence, not a new official-test mapping. The pinned Core inventory describes the related CLI case in `crates/herdr-core/tests/run.rs::a_program_that_says_it_stopped_working_returns_and_a_slow_one_keeps_running`; this test does not claim its other assertions.

The ledger remains partial. Remote routing, other error and configuration outcomes, and the remaining run behaviors are not established by this audit.

## Verification

With Nix JDK 17 and default SIGHUP, the checksum-verified pinned Core passed `./gradlew check jvmCoreTest --no-daemon --rerun-tasks`, the gate self-test, and the strict `jvm_core_gate.py build/test-results/jvmCoreTest`. Each of the five newly cited witness identities was removed separately from copied Core XML; the strict gate rejected each omission. The Core-only `scripts/conformance/report.py --results build/test-results/jvmCoreTest` reports `terminal.run` partial, all its cited witnesses passed, and no missing witnesses across the report. The reporter exits 1 because other methods remain partial or unmapped; this is not a release-conformance claim.
