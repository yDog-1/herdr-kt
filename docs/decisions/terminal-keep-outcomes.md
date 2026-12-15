# Terminal keep outcomes in Core 0.1.23

At Core `d21484342a1431b018f41e753b328ad049983649`, `schema/hc.openrpc.json` requires a boolean `keep` and a string `terminal` and returns a `Terminal`. `TerminalOperationsPayloadTest.keepPayload` checks the request and decoding against the independent terminal payload fixtures. Those fixtures are separate from the real-server evidence.

## Public results

Source paths in the tables are under `crates/herdr-core/src/` at the pin above. Test names are in `PinnedCoreTerminalKeepOutcomesTest` unless otherwise noted. The strict Core XML gate requires each test.

| Reply | Pinned source and typed evidence |
| --- | --- |
| Live terminal with a holder | `api.rs::terminal_keep` returns the updated public record for either boolean. `PinnedCoreTerminalOperationsTest.keepTogglesTheSameRecordAndRejectsFinished` checks both flags and readback. `keepResolvesLocalNamesAndRejectsMalformedTargets` checks both self selectors, the original address, and the unchanged PID. `routedKeepTargetsThePeerAndRewritesAddressLikeLabelsInItsReply` checks alias and ID routing, the same live peer PID for both flags, and that a bare target does not fall back to a peer or affect a same-named local record. |
| Holderless live terminal, `keep=true` | `api.rs::terminal_keep` leaves the record live and does not itself spawn a program. `keepOffFinishesParkedRecordAndHonorsAutoRemoval` checks the same pending `server_stop` state, null PID, and null finish time when enabling keep again. Recovery is separate in `kept.rs`. |
| Holderless live terminal, `keep=false` | `api.rs::terminal_keep` finishes the record and preserves the pending reason, defaulting to `holder_lost` when no reason was stored. `keepOffFinishesParkedRecordAndHonorsAutoRemoval` checks the `server_stop` result across another Core stop. `routedKeepOffReturnsFinishedRecordAfterHolderLoss` checks the returned `holder_lost` reason, a null PID, null exit code and signal, a finish timestamp, and direct peer readback. `keepReportsUnavailableAndIncompatibleAddedMachine` also checks the routed `server_stop` result after reconnection. |
| Holderless auto-removing terminal, `keep=false` | `runtime.rs::record_finish` may remove an `rm` terminal before `api.rs::record` reads the result. `keepOffFinishesParkedRecordAndHonorsAutoRemoval` shows that `not_found` can follow a successful finish and removal, not just a missing target at entry. The record remains absent after another Core stop. |

The inventory's `PinnedCoreLifecycleEventsContractTest.keepOffFinishesALostTerminal` already observes the raw reply and event order. It is not typed RPC evidence. The audit inspected #89 at `2bdc116469cb9385a2ad8ceca5c2c156876b416c` to avoid duplicating its cases. The RPC ledger retains its live-toggle witness from merged commit `15a331e6`. Its `ChannelCoreInteropTest` checks framed live toggles, channel usability and closure, kept-program exit, and shell launch without argv. Those tests do not check holderless keep replies, save failures, address routing, or the routed labels described below. This audit leaves the official and wire evidence from #89 unchanged.

`api.rs::terminal_keep` checks for a missing holder, not a null PID. A terminal that still has a holder during a pending spawn takes the live update path. The tests do not force that spawn schedule.

## Error replies

OpenRPC lists `not_found`, `invalid_params`, and `unavailable`. The router can also return `machine_unknown`, `denied`, or `needs_update`.

| Error | Pinned source and typed evidence |
| --- | --- |
| `-32000 not_found` | `terminals.rs::Registry::resolve` rejects a missing terminal; `api.rs::record` can report a terminal removed during the call. The local toggle test and the routed targeting test check missing local and peer targets. The parked-record test checks auto-removal. |
| `-32602 invalid_params` | `addr.rs::local` rejects malformed addresses; `api.rs::terminal_keep` rejects a finished record. Typed tests check both locally and on an added peer. The existing toggle test also sends a raw request on the SDK session to check rejection of a non-boolean value, which the typed binding cannot send. |
| `-32000 machine_unknown` and `-32000 denied` | `remote.rs::route` rejects an unknown machine prefix or refuses a mutation on a registered reverse-only peer. `keepResolvesLocalNamesAndRejectsMalformedTargets` checks the former. `keepDeniesReverseOnlyPeerEvenAfterDisconnect` checks the latter before and after the reverse line goes down. |
| `-32000 unavailable` | `remote.rs::line` reports an unreachable peer. `runtime.rs::flush_saved` can also fail after the in-memory mutation. `keepReportsLocalAndForwardedSaveFailuresAfterChangingTheFlag` blocks the registry write at `terminals.tmp` and checks the warning, retry hint, and changed flag both locally and on the peer. A save error does not prove the flag stayed unchanged. |
| `-32000 needs_update` | `remote.rs::line` rejects a protocol generation mismatch. `remote/run.rs::forward_once` translates `unknown_method` from a connected generation-1 peer. `keepReportsNeedsUpdateWhenConnectedPeerLacksMethod` supplies the error from a stdio fixture. Official Core performs the translation. The fixture is not an official release. |

## Routed labels and scope

In `remote.rs::map_addresses`, Core walks the reply recursively and treats strings under `address`, `parent`, `terminal`, `from`, and `removed` as addresses. That qualifies the record's address and parent, but can also rewrite free-form label values. The typed route test observes `terminal-peer/literal` and `terminal-peer/non-address` under the `address` and `parent` label keys. Direct peer readback still returns `literal` and `non-address`, and the `team` label remains `control` in both replies. This is the same pinned limitation as in [terminal label and get replies](terminal-label-outcomes.md#routed-replies-rewrite-two-free-form-label-values). The SDK preserves what Core sends. A passing discrepancy test does not establish label-value fidelity.

The [Core-only RPC ledger](../conformance/report-blocker.md#run) keeps `terminal.keep` partial. The tests do not isolate persistence timeout, post-open write failures, login-required or in-flight route loss, or other loss reasons such as Windows shutdown. A request timeout or lost line does not show whether the peer applied the mutation. Recovery timing, signal handling, and stream conformance are separate.
