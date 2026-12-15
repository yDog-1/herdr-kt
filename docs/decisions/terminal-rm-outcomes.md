# Terminal removal errors in Core 0.1.23

At Core `d21484342a1431b018f41e753b328ad049983649`, `schema/hc.openrpc.json` requires a string `terminal`, allows an omitted or nullable string `caller`, and returns `RemoveResult` with required string `removed`. The handler in `crates/herdr-core/src/api.rs::terminal_rm` does not use `caller`. `TerminalOperationsPayloadTest.rmPayload` covers the three caller forms against the pinned payload contract.

The OpenRPC method lists `not_found`, `machine_unknown`, `live`, and `unavailable`, all with code `-32000`. The typed tests also cover three outcomes absent from that list. The source paths below are under `crates/herdr-core/src/` at the same pin.

| SDK-visible outcome | Pinned source and required evidence |
| --- | --- |
| `RemoveResult` | `api.rs` returns the bare ID after removing a finished record. Self-qualified targets also return a bare ID. `remote/run.rs` and `remote.rs::localize` return the added machine alias with the ID, even when the request used the machine ID and a terminal name. Tests check that removal affects only the chosen Core. |
| `-32000 live` and `-32000 not_found` | `api.rs` rejects live records. `terminals.rs::Registry::resolve` reports a missing name or ID. Tests check local and forwarded errors, readback after a live refusal, and absence after removal. A bare name does not fall back to a peer. |
| `-32000 machine_unknown` and `-32602 invalid_params` | `remote.rs::route` rejects an unknown machine prefix. `addr.rs::local` rejects malformed local addresses. Tests check a bare empty string, malformed self-qualified targets, and an empty suffix forwarded to an added machine. |
| `-32000 denied` | `remote.rs::route` rejects removal against a registered reverse-only peer before checking its connection. The test checks the same denial before and after disconnect. |
| `-32000 unavailable` | `remote.rs::line` reports an unreachable added machine. After it reconnects, the test verifies that its finished record is still present and can be removed. Separately, `runtime.rs::flush_saved` reports a failed save after removal. Local and forwarded tests observe the error and confirm that the record is already absent. |
| `-32000 needs_update` | `remote.rs::line` reports a protocol generation mismatch. `remote/run.rs::forward_once` also translates a peer's `unknown_method` response. The second witness uses a generation-1 stdio fixture for the peer response only. The pinned official Core performs the routing and translation. |

The RPC ledger covers these public results. It does not certify Core's registry writer, retry timing, event delivery, or every line failure schedule. Save timeout and save I/O failure both report `unavailable` with the same retry hint. Initial dial expiry, login required, and line loss can also report `unavailable`. A lost line does not establish whether a removal reached the peer.

The [#55 official-test mapping](https://github.com/yDog-1/herdr-kt/pull/55) remains scoped to `crates/herdr-core/tests/m1.rs::rm_removes_only_finished_terminals`. That case checks the live refusal and the removal of a finished record, not every `terminal.rm` result.

To reproduce, run the [pinned Core RPC evidence checks](../conformance/report-blocker.md#run). The report must list `terminal.rm` as `passed`. SDK callers can distinguish the error classes by code and `data.kind`. They cannot assume an `unavailable` result left the record unchanged.
