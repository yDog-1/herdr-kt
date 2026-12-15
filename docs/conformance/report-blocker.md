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

## Current result

The pinned-Core run passed 100 tests with no failures, errors, or skips. The strict gate passed. The ledger links all 36 schema methods through 52 passing assertions: 35 partial, one full, zero unmapped, and zero incomplete. The full method is `rpc.discover`. Every linked test identity is required by the strict gate. The ledger exits 1 because partial evidence is not full coverage. Reproduce these counts with the commands above.

## Audit and limits

`scripts/conformance/rpc-evidence.json` maps an exact JUnit class and test name to an observable assertion and a reviewed `partial` or `full` scope. A `full` review must cover the method's required success and failure cases; a passing test alone does not establish that scope. Add an entry only after reading its SDK test and confirming it exercises the public typed binding against pinned Core. Keep partial evidence partial until all required cases are reviewed. A raw protocol test or a transport-only test is not typed RPC evidence.

The `server.status` witness checks live and finished counts across a stop and replacement Core. Its coverage remains partial: it does not verify every status field or holder state. The `server.stop` witness does not schedule the `unavailable` error during restart or verify kept-terminal recovery. Core `crates/herdr-core/src/api.rs` at `d21484342a1431b018f41e753b328ad049983649` defines the status counts and the stop error guard.

The ledger records typed assertions in mandatory `jvmCoreTest` cases. Entries identify the exact test and observed behavior. Calls used only for setup or cleanup and raw-wire assertions are not evidence for those methods. An entry does not claim all assertions in its test or all cases for its method. The remaining methods are partial.

The `jvmCoreTest` filter selects the `conformance` package. Typed tests in the `session` package include attach, wait, file, document, and machine assertions, but their identities are absent from this task's XML. They are not mapped here. Run and audit those tests in an appropriate mandatory suite before adding their evidence. Raw-wire attach, wait, file, and event tests do not substitute for typed RPC assertions.

The ledger does not inspect callable public bindings or parameter and result schemas. It does not cover official test inventory, frames, events, capabilities, stream transitions, compatibility, or Android. Complete those checks independently before release. The [phase 6 checklist](../progress/06-conformance.md) and [release checklist](../progress/07-release.md) remain open.
