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

## Routed replies rewrite two free-form label values

The pinned OpenRPC description says labels are free-form and never interpreted. In Core 0.1.23, `remote.rs::map_addresses` descends into the returned `labels` object and treats keys such as `address` and `parent` as record address fields.

The required test `PinnedCoreTerminalLabelOutcomesTest.routedLabelAndGetRewriteValuesForAddressAndParentLabels` records the difference with two official Core instances:

| Label key | Value sent and read directly on the peer, including after restart | Value in routed `terminal.label` and `terminal.get` replies |
| --- | --- | --- |
| `address` | `literal` | `terminal-peer/literal` |
| `parent` | `non-address` | `terminal-peer/non-address` |
| `team` | `control` | `control` |

The rewrite is in Core's reply routing, not peer storage or the SDK. An independent typed probe reproduced it at SDK commit `51a5056a` and its parent `56db9a10`. The SDK decodes the replies without normalizing their contents.

Run the [pinned Core RPC evidence checks](../conformance/report-blocker.md#run). The required tests cover the returned terminal and each distinct error listed above. The Core-only report still lists `terminal.label` as `partial` because routed replies do not preserve all free-form label values as described by the schema. A passing test for the discrepancy is not evidence of label-value fidelity.
