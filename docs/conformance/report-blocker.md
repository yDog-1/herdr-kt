# Real-server RPC evidence ledger

The ledger compares the pinned OpenRPC method names with manually reviewed typed SDK assertions and JUnit XML. It is an initial gap report, not a conformance or release report. The schema is from Core commit `d21484342a1431b018f41e753b328ad049983649`; its SHA-256 is `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`.

## Run

Run from the repository root with JDK 17 available:

```sh
python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon --rerun-tasks
python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest
python3 scripts/conformance/report.py --results build/test-results/jvmCoreTest > rpc-report.json
python3 -m unittest discover -s scripts/conformance -v
```

The report is JSON. Exit 0 means every schema method has full reviewed evidence and every mapped test passed. Exit 1 means at least one method is unmapped, partial, missing, failed, or skipped. Exit 2 means an input is invalid, including duplicate schema methods, mapping entries or JUnit identities. The report lists every method and each mapped assertion's test result. `--schema`, `--schema-sha256`, and `--mapping` support isolated fixture tests. Use the defaults for the pinned report. The tool does not establish XML freshness or binary provenance; run the pinned-Core command first and retain its log with the report.

## Coverage

The ledger maps all 36 schema methods. Every linked test identity is required by the strict gate. The ledger exits 1 even when all tests pass while any mapping remains partial. Run the commands above for the current test results.

## Audit and limits

`scripts/conformance/rpc-evidence.json` maps an exact JUnit class and test name to an observable assertion and a reviewed `partial` or `full` scope. A `full` review must cover the method's required success and failure cases; a passing test alone does not establish that scope. Add an entry only after reading its SDK test and confirming it exercises the public typed binding against pinned Core. Keep partial evidence partial until all required cases are reviewed. A raw protocol test or a transport-only test is not typed RPC evidence.

The ledger records typed assertions in mandatory `jvmCoreTest` cases. Entries identify the exact test and observed behavior. Calls used only for setup or cleanup and raw-wire assertions are not mapped.

`rpc.discover` has full real-server evidence: `PinnedCoreServerRpcContractTest.discoverReturnsPinnedOpenRpcInBothModes` compares the complete document through the public binding in plain and framed modes. At Core commit `d21484342a1431b018f41e753b328ad049983649`, `schema/hc.openrpc.json` lists no parameters or method-specific errors; `crates/herdr-core/src/api.rs::rpc_discover` returns `openrpc()`, whose document is assembled by `crates/herdr-core/src/rpc.rs::openrpc`. This assessment does not establish payload, protocol, or overall conformance.

`PinnedCoreTypedLifecycleInteropTest.terminalLifecycleBindingsDecodeAgainstThePinnedCore` covers keys, wait, read, label, list, and removal. It also checks that a typed get returns `not_found` after removal. The corresponding label and removal behavior is tested in `crates/herdr-core/tests/m1.rs` at the pinned commit, in `labels_are_stored_filtered_and_removed` and `rm_removes_only_finished_terminals`.

The `jvmCoreTest` filter selects the `conformance` package. Other typed tests in the `session` package are not mapped unless their assertions have been run and audited in the mandatory suite. Raw-wire tests do not substitute for typed RPC assertions.

Before the lifecycle test was added, the strict gate rejected the baseline XML because the required test was missing. The gate passed after adding the test. Changing its expected post-removal error to `invalid_params` made the test fail with actual `not_found`. Restoring the expectation made it pass.

The ledger does not inspect callable public bindings or parameter and result schemas. It does not cover official test inventory, frames, events, capabilities, stream transitions, compatibility, or Android. Complete those checks independently before release. The [phase 6 checklist](../progress/06-conformance.md) and [release checklist](../progress/07-release.md) remain open.
