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

The pinned-Core suite and its strict JUnit gate passed. The ledger links all 36 schema methods to passing assertions. `doc.get`, `rpc.discover`, and `templates.list` have full evidence, and 33 methods have partial evidence. The ledger exits 1 because partial evidence is not full coverage. Use the commands above to get the current test and assertion counts.

## Audit and limits

`scripts/conformance/rpc-evidence.json` maps an exact JUnit class and test name to an observable assertion and a reviewed `partial` or `full` scope. A `full` review must cover the method's required success and failure cases; a passing test alone does not establish that scope. Add an entry only after reading its SDK test and confirming it exercises the public typed binding against pinned Core. Keep partial evidence partial until all required cases are reviewed. A raw protocol test or a transport-only test is not typed RPC evidence.

The `server.status` witnesses check live and finished counts across a stop and replacement Core. They also check identity and version against typed `hello`, a stable positive PID, growing uptime, and the transition from no holder to one current holder. Copies of the official executable in temporary directories verify explicit null install origin for a plain install and `mise` for a managed path. The isolated runtime returns explicit null for both logout-linger fields. `server.status` remains partial. The witnesses do not cover draining holders, other package-manager origins, or known systemd logout-linger results. There is no `server.env` RPC in the pinned schema.

The `server.stop` witness does not schedule the `unavailable` error during restart or verify kept-terminal recovery. Pinned Core sources at `d21484342a1431b018f41e753b328ad049983649`: `schema/hc.openrpc.json` and `crates/herdr-core/src/{api.rs,api/types.rs,client.rs,platform/systemd.rs}`.

The ledger records typed assertions in mandatory `jvmCoreTest` cases. Entries identify the exact test and observed behavior. Calls used only for setup or cleanup and raw-wire assertions are not evidence for those methods. An entry does not claim all assertions in its test or all cases for its method. The remaining methods are partial.

The `jvmCoreTest` filter selects the `conformance` package. Typed tests in the `session` package include attach, wait, file, document, and machine assertions, but their identities are absent from this task's XML. They are not mapped here. Run and audit those tests in an appropriate mandatory suite before adding their evidence. Raw-wire attach, wait, file, and event tests do not substitute for typed RPC assertions.

The ledger does not inspect callable public bindings or parameter and result schemas. It does not cover official test inventory, frames, events, capabilities, stream transitions, compatibility, or Android. Complete those checks independently before release. The [phase 6 checklist](../progress/06-conformance.md) and [release checklist](../progress/07-release.md) remain open.

### Document reads

The pinned `schema/hc.openrpc.json` declares four `doc.get` errors. Under `crates/herdr-core/src/` at the SHA above, the handlers and router explain the cases the SDK can observe:

| Error | Typed evidence and Core source |
| --- | --- |
| `-32602 invalid_params` | Local and forwarded invalid names. `api/doc.rs` checks names through `addr.rs` before reading. |
| `-32000 machine_unknown` | An unknown selector and a registered reverse-only peer after disconnect. `remote.rs` rejects reverse-only peers as `on` selectors before checking their connection. |
| `-32000 unavailable` | An unreachable added machine and an added machine that needs login. `remote.rs` maps both line states to the same error kind. |
| `-32000 needs_update` | An incompatible handshake and an `unknown_method` reply from a connected generation-1 fixture peer. `remote.rs` handles the handshake state. `remote/run.rs` translates the peer's `-32601 unknown_method` to `-32000 needs_update`. |

The missing-method fixture does not represent an official release. The pinned binary always dispatches `doc.get` in `api.rs`, and the audited Core tags from `v0.1.10` through `v0.1.23` all include it. The fixture supplies only the peer response. The official local Core performs the routing and error translation, and the SDK receives the translated error through `DocGetRpc`.

The audit covers the public `doc.get` outcomes, not every transport schedule. Initial dial expiry, in-flight line loss, and request timeout can also produce `unavailable`. The tests do not isolate those paths or establish when they fire. The pinned schema does not distinguish them as separate `doc.get` errors.
