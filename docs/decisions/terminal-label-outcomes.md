# Terminal label outcomes in Core 0.1.23

At Core `d21484342a1431b018f41e753b328ad049983649`, `schema/hc.openrpc.json` requires a string `terminal` and a `labels` object with string values. It returns a `Terminal`. `TerminalOperationsPayloadTest.labelPayload` checks the typed request and how the SDK decodes label maps. The RPC ledger combines the existing local update and event tests with `PinnedCoreTerminalLabelOutcomesTest`. All cited tests are mandatory in the Core XML gate.

The pinned schema lists four errors. The routing code also returns `denied` and `needs_update`. Source paths in the table are under `crates/herdr-core/src/` at the pin above.

| SDK-visible result | Pinned source and test evidence |
| --- | --- |
| `Terminal` | `api.rs::terminal_label` returns the updated record for live and finished terminals. `terminals.rs::Registry::label` removes a key when its value is empty and preserves labels absent from the patch. `remote.rs` resolves bare targets locally and rewrites the result address to the added machine alias on a forwarded call. Tests check bare, self-qualified, and peer-qualified targets and read the acknowledged labels after a peer restart. |
| `-32000 not_found` and `-32000 machine_unknown` | `terminals.rs::Registry::resolve` rejects a missing terminal. `remote.rs::route` rejects an unknown machine prefix. Tests check both classes locally and `not_found` on a connected peer. A bare name does not fall back to the peer. |
| `-32602 invalid_params` | `addr.rs::local` rejects malformed terminal addresses. `terminals.rs::check_label_key` rejects empty keys and keys with `=`. Tests check both rules and verify that an invalid patch leaves existing labels intact, including after forwarding. |
| `-32000 unavailable` | `remote.rs::line` reports an unreachable added machine. `runtime.rs::flush_saved` also reports a save failure, with a warning that the operation may already have completed. Tests observe changed labels after both local and forwarded save failures. An SDK caller cannot infer that `unavailable` left the record unchanged. |
| `-32000 denied` | `remote.rs::route` refuses label changes against a registered reverse-only peer. The test checks the refusal before and after disconnect. |
| `-32000 needs_update` | `remote.rs::line` reports a protocol generation mismatch. `remote/run.rs::forward_once` also translates `unknown_method` from a connected peer. The missing-method test uses a local stdio fixture for the peer response. The pinned official Core routes the request and returns `needs_update`. |

The tests cover public results, not Core's registry writer, timing, or retry mechanisms. Dial expiry, login required, line loss, and save timeout also use `unavailable`. A dropped connection does not prove whether a request reached the peer. The official `crates/herdr-core/tests/m1.rs::labels_are_stored_filtered_and_removed` mapping and event-stream conformance are separate from this RPC audit.

Run the [pinned Core RPC evidence checks](../conformance/report-blocker.md#run). The Core-only report should list `terminal.label` as `passed`. The report still exits 1 while other methods remain partial.
