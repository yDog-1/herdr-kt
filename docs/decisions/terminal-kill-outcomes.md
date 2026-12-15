# Pinned `terminal.kill` outcomes

Core v0.1.23 at `d21484342a1431b018f41e753b328ad049983649` takes a `terminal` string and an optional nullable `caller`. It returns the observed `Terminal` record. `TerminalOperationsPayloadTest.killPayload` checks the typed request and decoder against the independent payload fixture. The Core tests below use `TerminalKillRpc.kill` against the checksum-verified Linux x86-64 release.

## Returned records

Source paths are under `crates/herdr-core/src/` at the pinned commit. Tests are in `PinnedCoreTerminalKillOutcomesTest` unless a different class is named. The strict Core XML gate requires the exact class and method of each witness.

| Outcome | Source and typed witness |
| --- | --- |
| Live terminal finishes with a signal or exit code | `runtime.rs::kill`, `runtime.rs::record_finish`, and `terminals.rs::Registry::finish` preserve the exit metadata and report reason `killed`. [#90](https://github.com/yDog-1/herdr-kt/pull/90), merged as `04d40a64`, requires `PinnedCoreTerminalRpcContractTest.killHangsUpThenEscalates` for HUP and KILL on unkept terminals. `killReportsTermAndHandledHangupExitCode` checks signal 15 after ignored HUP and exit code 23 with a null signal when a HUP handler exits. Both return a finish timestamp. |
| Kept terminal finishes | [#89](https://github.com/yDog-1/herdr-kt/pull/89), merged as `15a331e6`, requires `ChannelCoreInteropTest.keepTogglesLeaveTheChannelUsableUntilExplicitKill`. It verifies the address, `finished`, and `killed` after keep toggles. `killReportsUnavailableAndIncompatiblePeerThenFinishesItsParkedRecord` kills a kept record parked after server stop. Core preserves `keep=true` and finishes the record with null PID, exit code, and signal. Direct peer readback matches the reply apart from address qualification. |
| Already-finished terminal is returned as observed | `api.rs::terminal_kill` skips the kill for a finished record. `killResolvesLocalSelectorsAndReturnsAlreadyFinishedRecord` compares the full typed record for an earlier natural exit and for a repeated kill. Neither changes the finish time or exit metadata. |
| Parent caller has seen its child's exit | `api.rs::terminal_kill` calls `notes.rs::Core::saw` after the kill. `onlyTheParentCallerAcknowledgesTheExitCausedByKill` checks the effect through a typed child wait. The child killed with a sibling as caller is still reported as news. The child killed with its parent as caller is not. |
| Added peer returns a qualified terminal | `remote.rs::route` resolves the peer ID or alias. `routedKillTargetsThePeerAndRewritesAddressLikeLabelsInItsReply` checks the qualified address and parent, the finished record on the peer, and the still-live, same-named local terminal. The routed reply has the label discrepancy below. |

## Errors

OpenRPC lists `not_found`, `machine_unknown`, and `unavailable`. Address parsing and routing expose additional error kinds.

| Error | Source and typed witness |
| --- | --- |
| `-32000 not_found` | `terminals.rs::Registry::resolve` rejects absent targets. The local and routed selector tests check both locations and show that a bare name does not fall back to a peer. `killOfAutoRemovingTerminalReturnsNotFoundAfterRemovingIt` checks `api.rs::record` after `runtime.rs::record_finish` removes an `rm` terminal. In that case the reply says the terminal was removed, and typed readback confirms its absence. |
| `-32602 invalid_params`, `-32000 machine_unknown` | `addr.rs::local` rejects malformed targets locally and on an added peer. `remote.rs::route` rejects an unknown machine prefix. An empty prefix, as in `/t1`, reaches the router before local validation and also yields `machine_unknown`. The selector tests cover the local Core name and ID, peer alias, and peer ID. |
| `-32000 denied` | `remote.rs::route` refuses kill on a registered reverse-only peer. `killDeniesReverseOnlyPeerBeforeAndAfterDisconnect` observes the refusal with and without a line. A reverse get distinguishes a disconnected line from an absent peer entry. The direct target remains live. |
| `-32000 unavailable` | `remote.rs::line` reports an unreachable or login-required added peer. The parked-record test checks the unreachable case. `PinnedCoreMachineRpcContractTest.killReportsUnavailableWhenAddedPeerNeedsLogin` uses the existing local stdio dial fixture to check the login case and its hint. `runtime.rs::flush_saved` can also return `unavailable` after ending the program. `killReportsLocalAndForwardedSaveFailuresAfterFinishing` blocks `terminals.tmp` and checks the save warning and retry hint, then reads the finished record directly. A save error does not mean the program is still running. |
| `-32000 needs_update` | `remote.rs::line` rejects a peer that speaks another generation. The parked-record test checks that error before restoring the line. `remote/run.rs::forward_once` translates `unknown_method` from a connected generation-1 peer. `killReportsNeedsUpdateWhenConnectedPeerLacksMethod` supplies that reply with a stdio fixture, not a released peer. The official routing Core supplies the translated error and hint. |

## Routed replies rewrite free-form label values

`remote.rs::map_addresses` recursively qualifies strings under `address`, `parent`, `terminal`, `from`, and `removed`, including strings in `Terminal.labels`. The routed kill reply returns `terminal-peer/literal` and `terminal-peer/non-address` under `address` and `parent`. Direct peer readback preserves `literal` and `non-address`. The label `team=control` stays unchanged in both views. The focused fidelity assertion failed with those two rewritten values. The required test now checks the exact discrepancy. The SDK does not change the Core reply or the stored labels. This is the same pinned limitation as in [keep replies](terminal-keep-outcomes.md#routed-labels-and-scope) and [label and get replies](terminal-label-outcomes.md#routed-replies-rewrite-two-free-form-label-values).

The [Core-only RPC ledger](../conformance/report-blocker.md#run) keeps `terminal.kill` partial. The tests do not force a still-live reply after escalation times out, a pending spawn, a concurrent holder loss, a registry flush timeout, initial dial expiry, or loss of a line during a forwarded kill. A lost reply does not establish whether the peer performed the kill. The tests do not separately drive parent acknowledgment across a peer. They verify typed replies and readback on fixture-owned terminals, not Core's process-group behavior, stream lifecycle, event order, or exact signal deadlines. The official and wire mappings from #89 and #90 are unchanged.

## Verification

Run from the repository root. Nix supplies JDK 17, and `with_pinned_core.py` verifies the archive against `upstream.lock` before running Gradle.

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/conformance/test_report.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest
  python3 scripts/conformance/report.py --results build/test-results/jvmCoreTest > rpc-report.json'
```

Gradle `check`, `jvmCoreTest`, and the strict XML gate passed. The Core-only report exited 1 and listed `terminal.kill` as `partial`, with all 13 mapped witnesses passed. The report uses only `jvmCoreTest` XML. Check `methods["terminal.kill"]` for the method status and individual witness results.
