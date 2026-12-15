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

The pinned-Core suite and its strict JUnit gate passed. The ledger links all 36 schema methods to passing assertions. `doc.get`, `doc.set`, `rpc.discover`, and `templates.list` have full evidence, and 32 methods have partial evidence. The ledger exits 1 because partial evidence is not full coverage. Use the commands above to get the current test and assertion counts.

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

### Document writes

The pinned `schema/hc.openrpc.json` declares six error code and kind pairs for `doc.set`. A successful call returns the next version, persists the opaque JSON value or tombstone, and emits a document event. Typed tests observe these results through writes, readback across restart, and a framed subscription.

The table traces the error pairs to the pinned sources under `crates/herdr-core/src/`.

| Error | Typed evidence and Core source |
| --- | --- |
| `-32602 invalid_params` | Invalid local and forwarded names, and a value one byte above the 1 MiB serialized JSON limit. `api/doc.rs` checks the name through `addr.rs` and measures the serialized value. |
| `-32000 conflict` | Stale writes cannot overwrite a competing update or resurrect a tombstone, including with version zero. A conflict forwarded from a real peer keeps the current version in its message and preserves its retry hint. Reading the current version lets a subsequent routed write succeed. `api/doc.rs` compares the versions and `remote/run.rs` passes the conflict through. |
| `-32603 internal` | `api/doc.rs` reports `document version exhausted` when a matching version cannot advance. A separate save failure reports `cannot save document: …`. `rpc.rs` sets `data.kind` to `internal` and `data.hint` to an empty string for both. The tests observe both diagnostics and check that a real peer's save error reaches the SDK unchanged. |
| `-32000 machine_unknown` | An unknown selector and a registered, disconnected reverse-only peer. `remote.rs` rejects reverse-only peers as `on` selectors. |
| `-32000 unavailable` | An unreachable added machine and one that needs login. `remote.rs` maps both line states to the same kind. |
| `-32000 needs_update` | An incompatible handshake and an `unknown_method` reply from a connected generation-1 stdio fixture. `remote.rs` handles the handshake state. `remote/run.rs` translates the missing method and adds the update hint. The fixture is not an official release. The pinned local Core performs the translation. |

`doc.set` has full evidence for the pinned SDK contract. `StoragePayloadContractTest.docSetPayload` checks the request shape, omitted and explicit-null selectors, opaque JSON, unsigned versions, and malformed results. `scripts/validate_rpc_payload_contracts.py` independently checks the storage fixtures against the pinned schema.

The exhaustion test seeds only the fixture's `docs.json` at `u64::MAX - 1` before Core starts. A typed write reaches `u64::MAX` and emits its event. The next matching write fails with the exhaustion diagnostic and empty hint. The value, version, and saved bytes stay unchanged. The next successful write's event follows without a gap or an intervening event.

The save tests block the temporary path with a directory inside the fixture. Locally, a failed update preserves the previous value and version, a failed insertion leaves the name absent, and neither emits a document event. The peer test compares the direct and routed errors, checks unchanged peer state and saved bytes, and retries successfully after removing the directory. The router in `remote/run.rs` passes through both internal errors via the same branch. The tests do not separately route exhaustion.

`paths.rs::write_atomic` returns an I/O error if opening, writing, syncing, or renaming the temporary file fails. All four cases reach the same rollback in `api/doc.rs` before any document event. They have the same error code, kind, empty hint, and save-message prefix. Only the OS diagnostic suffix can differ. The pinned schema and `schema/README.md` do not define separate outcomes for those stages. The tests isolate failure to open `docs.tmp`, not post-open write, sync, or rename failures or temporary-file residue.

The routing tests do not isolate dial expiry, in-flight line loss, or request timeout. An `unavailable` reply after line loss does not establish whether a write reached the peer.
