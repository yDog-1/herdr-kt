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

## Baseline result

See the [same-revision evidence baseline](baseline-233.md) for the generated RPC result, exact SDK revision, and outstanding work. Use the commands above to measure another revision.

## Audit and limits

`scripts/conformance/rpc-evidence.json` maps an exact JUnit class and test name to an observable assertion and a reviewed `partial` or `full` scope. A `full` review must cover the method's required success and failure cases; a passing test alone does not establish that scope. Add an entry only after reading its SDK test and confirming it exercises the public typed binding against pinned Core. Keep partial evidence partial until all required cases are reviewed. A raw protocol test or a transport-only test is not typed RPC evidence.

The `server.status` witnesses check live and finished counts across a stop and replacement Core. They also check identity and version against typed `hello`, a stable positive PID, growing uptime, and the transition from no holder to one current holder. Copies of the official executable in temporary directories verify explicit null install origin for a plain install and `mise` for a managed path. The isolated runtime returns explicit null for both logout-linger fields. `server.status` remains partial. The witnesses do not cover draining holders, other package-manager origins, or known systemd logout-linger results. There is no `server.env` RPC in the pinned schema.

The ledger records typed assertions in mandatory `jvmCoreTest` cases. Entries identify the exact test and observed behavior. Calls used only for setup or cleanup and raw-wire assertions are not evidence for those methods. An entry does not claim all assertions in its test or all cases for its method. The remaining methods are partial.

The `jvmCoreTest` filter selects the `conformance` package. Typed tests in the `session` package include attach, wait, file, document, and machine assertions, but their identities are absent from this task's XML. They are not mapped here. Run and audit those tests in an appropriate mandatory suite before adding their evidence. Raw-wire attach, wait, file, and event tests do not substitute for typed RPC assertions.

The ledger does not inspect callable public bindings or parameter and result schemas. It does not cover official test inventory, frames, events, capabilities, stream transitions, compatibility, or Android. Complete those checks independently before release. The [phase 6 checklist](../progress/06-conformance.md) and [release checklist](../progress/07-release.md) remain open.

### Machine list

The [machine list audit](../decisions/machine-list-outcomes.md) maps profile fields, membership, and all five pinned public line states to required typed tests. It covers exclusion of live and disconnected reverse-only peers. The full RPC result scope does not establish SSH, systemd, or other platform integration.

### Server stop

At Core `d21484342a1431b018f41e753b328ad049983649`, `schema/hc.openrpc.json` declares no parameters and a `StopResult` with required boolean `stopped`. Its error list is empty, but `crates/herdr-core/src/api.rs` dispatches `Empty` and the handler returns `unavailable` if a restart is prepared. Otherwise it returns `stopped: true`, even when the shutdown flush reports an error. The CLI's `stopped: false` when no Core is running is not a result from this RPC. `ServerRpcPayloadContractTest.stopSendsEmptyParamsAndRejectsInvalidResults` and the independent `server-rpc.json` fixture validator cover the empty request, boolean result, extra result members, and malformed results.

The required `stopAcknowledgesCallerAndClosesBothConnections` test checks the framed reply, both stdio exits, replacement Core status, and the unkept terminal's `finished` state and `server_stop` reason. `plainStopParksKeptTerminalForANewShellAndPreservesFinishedTerminal` checks the plain reply and exit, a kept terminal parked at its original address with no PID and reason `server_stop`, and recovery at that address with a new shell and PID. An already-finished kept terminal still reports its original exit. `stopWhileCoreIsRestartingReturnsUnavailable` holds open an isolated registry write during handoff, verifies the error code, kind, and retry hint, then checks that the existing program survives at the same PID. For the pinned lifecycle evidence, see `crates/herdr-core/src/{server.rs,rpc.rs,runtime.rs,runtime/tests.rs,terminals.rs,kept.rs,restart.rs,cli/server.rs}` and `crates/herdr-core/tests/keep.rs`.

This closes the SDK-visible `server.stop` RPC outcomes only. The tests do not force a registry flush timeout or verify signal escalation, restart-note deletion, a caller inside the terminal being stopped, agent-specific resume, or attach and event stream termination. `server.restart` remains partial; the handoff is setup for the stop refusal, not a restart audit.

### Server restart

At pinned Core `d21484342a1431b018f41e753b328ad049983649`, `schema/hc.openrpc.json` declares an optional nullable `environment` map, requires `PATH` for a replacement environment in its description, and lists `-32602 invalid_params`. The map schema itself does not require the key structurally. In `crates/herdr-core/src/restart.rs`, `replacement_environment` rejects a missing `PATH` before `prepare` sets the restart flag. `api.rs::server_restart` maps that `InvalidInput` to `RpcError::invalid_params`; `rpc.rs` supplies `data.kind` and `data.hint`.

`PinnedCoreRestartSdkInteropTest.restartRejectsReplacementEnvironmentWithoutPath` sends a synthetic replacement map without `PATH` to disposable, checksum-pinned Core. The typed call throws `RpcException` with code `-32602`, kind `invalid_params`, message `replacement environment must include PATH`, and hint ``see `hc schema` ``. Typed `server.status` succeeds on the original session after rejection and reports the same positive Core PID. The required JUnit manifest names this exact witness; its negative control removes only that testcase and checks that the gate rejects the report even with the successful replacement witness still present. Run the strict gate and RPC report above against fresh XML from the same clean SDK revision.

The existing successful restart witnesses are unchanged. `server.restart` remains partial: this slice does not verify other invalid environment entries or the implementation's `internal` outcome when Core is already stopping or restarting.

### Terminal keep

The [terminal keep audit](../decisions/terminal-keep-outcomes.md) maps the live and holderless replies, auto-removal, and local and routed errors to required typed tests. A failed save can return `unavailable` after changing the flag. `terminal.keep` remains partial because a routed reply can rewrite free-form label values, as in label and get replies.

### Terminal kill

The [terminal kill audit](../decisions/terminal-kill-outcomes.md) maps retained and auto-removing results, caller acknowledgment, and routing and save errors to required typed tests. A save error can follow a completed kill. `terminal.kill` remains partial because pinned Core rewrites free-form `address` and `parent` label values in routed replies.

### Terminal labels

The [terminal label audit](../decisions/terminal-label-outcomes.md) maps the returned terminal, the four OpenRPC errors, and two additional routing errors to required typed tests. An `unavailable` save error does not mean that the labels stayed unchanged. `terminal.label` remains partial. Pinned Core rewrites `address` and `parent` label values in routed label and get replies, while the peer stores the original values.

### Terminal reads

The [terminal read audit](../decisions/terminal-read-outcomes.md) maps typed live, finished, and routed outcomes, including the missing-history checks from #83. `terminal.read` remains partial. With the largest unsigned `lines` request, pinned Core omits available live output but still reports `complete=true`. The SDK preserves that reply.

### Terminal removal

The [terminal removal audit](../decisions/terminal-rm-outcomes.md) maps the success result, the four OpenRPC errors, and three additional router and address errors to required typed tests.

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
