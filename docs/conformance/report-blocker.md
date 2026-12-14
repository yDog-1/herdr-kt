# Real-server RPC evidence ledger

The ledger compares the pinned OpenRPC method names with manually reviewed typed SDK assertions and JUnit XML. It is an initial gap report, not a conformance or release report. The schema is from Core commit `d21484342a1431b018f41e753b328ad049983649`; its SHA-256 is `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`.

## Run

Run from the repository root with JDK 17 available:

```sh
python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon --rerun-tasks
python3 scripts/conformance/report.py --results build/test-results/jvmCoreTest > rpc-report.json
python3 -m unittest discover -s scripts/conformance -v
```

The report is JSON. Exit 0 means every schema method has full reviewed evidence and every mapped test passed. Exit 1 means at least one method is unmapped, partial, missing, failed, or skipped. Exit 2 means an input is invalid, including duplicate schema methods, mapping entries or JUnit identities. The report lists every method and each mapped assertion's test result. `--schema`, `--schema-sha256`, and `--mapping` support isolated fixture tests. Use the defaults for the pinned report. The tool does not establish XML freshness or binary provenance; run the pinned-Core command first and retain its log with the report.

## Audit and limits

`scripts/conformance/rpc-evidence.json` maps an exact JUnit class and test name to an observable assertion and a reviewed `partial` or `full` scope. A `full` review must cover the method's required success and failure cases; a passing test alone does not establish that scope. Add an entry only after reading its SDK test and confirming it exercises the public typed binding against pinned Core. Keep partial evidence partial until all required cases are reviewed. A raw protocol test or a transport-only test is not typed RPC evidence.

The ledger records typed assertions in mandatory `jvmCoreTest` cases. In addition to hello, status, run, exec, and restart, it maps attach, get, file read, and filtered event subscriptions already in the mandatory suite. A lifecycle test adapted from `HerdrSessionCoreInteropTest.terminalLifecycleBindingsDecodeAgainstThePinnedCore` uses `PinnedCoreFixture` and adds keys, wait, read, label, list, and removal behavior. Its post-removal typed get checks the `not_found` failure. The pinned Core sources `crates/herdr-core/tests/m1.rs::labels_are_stored_filtered_and_removed` and `::rm_removes_only_finished_terminals` at `d21484342a1431b018f41e753b328ad049983649` provide the corresponding label and removal behavior; `schema/hc.openrpc.json` at the same commit defines the typed RPCs. Calls used only for setup or cleanup and raw-wire assertions are not mapped. Every mapped method remains partial because its complete success and failure cases have not been audited.

The `jvmCoreTest` filter selects the `conformance` package. Other typed tests in the `session` package are not mapped unless their assertions have been run and audited in the mandatory suite. Raw-wire tests do not substitute for typed RPC assertions.

On the baseline pinned run, the report listed 5 partial and 31 unmapped methods out of 36. Requiring `PinnedCoreTypedLifecycleInteropTest.terminalLifecycleBindingsDecodeAgainstThePinnedCore` against that XML failed with its missing identity. After adding the test, the strict manifest passed and the report listed 15 partial and 21 unmapped methods, with no full methods. As a negative control, changing the expected post-removal error to `invalid_params` failed with expected `invalid_params` but actual `not_found`; restoring it passed. Both reports exit 1 because the release gate remains incomplete; these counts describe the pinned schema and are not fixed targets.

The ledger does not inspect callable public bindings or parameter and result schemas. It does not cover official test inventory, frames, events, capabilities, stream transitions, compatibility, or Android. Complete those checks independently before release. The [phase 6 checklist](../progress/06-conformance.md) and [release checklist](../progress/07-release.md) remain open.
