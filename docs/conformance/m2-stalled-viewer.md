# Stalled viewer evidence

At Core commit `d21484342a1431b018f41e753b328ad049983649`, [`m2.rs::a_stalled_viewer_blocks_nobody_and_catches_up_with_a_repaint`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/tests/m2.rs#L276-L301) starts an eight-million-byte flood after attaching a stalled active viewer and a live observer. The observer renders `DONE`. The stalled viewer receives at most its 256 KiB credit, its connection answers `server.status` in under one second, and after a 64 MiB credit grant its rendered screen contains `DONE` with less than 6 MiB received.

The [official ledger](../../scripts/conformance/official-evidence.json) maps the case as partial. Its three required identities establish different observations:

- `PinnedCoreAttachContractTest.stalledViewerStaysWithinItsCreditWindow` starts the eight-million-byte flood before either attach, with no gate. The raw observer receives DATA containing `DONE`. Without replenishing the stalled viewer's credit, the test receives more than zero and at most 256 KiB, without `DONE`. Its connection returns a positive status PID in under one second. After a 64 MiB credit grant, its DATA contains `DONE`, with more than 256 KiB and less than 6 MiB received in total. These observations do not establish the official gated sequence, exercise typed streams, or render a Ghostty grid.
- `PinnedCoreRepaintOverflowTest.stalledViewerRepaintsOnlyAfterCrossingThePendingLimit` uses typed streams on one session. A distinct active stream consumes bounded bursts while the stalled stream reaches its credit window. Typed status responds. Crossing 4 MiB pending yields a CAN-prefixed repaint containing the updated grid, followed by live DATA. This does not establish the official one-second bound or the exact observer flood scenario.
- `PinnedCoreObserverResizeBacklogTest.stalledObserverReceivesOnlyLatestGridAndRepaintInsteadOfBacklog` uses a typed observer on a separate session. It checks that resize replaces queued output with the latest grid and repaint, then receives live DATA. This is resize-driven replacement, not overflow.

The existing `TerminalViewerControlInteropTest.aStalledViewerBlocksNobodyAndCatchesUpWithARepaint` is not in the required manifest. Like the raw witness, its program starts flooding before both attaches, so neither establishes the official gated independent-progress sequence. The raw witness is still relevant to the narrower credit, status timing, and byte observations above. The typed interop test instead bounds SDK buffering with an extra frame allowance and uses a 1.5-second status limit. It does not establish the raw credit and one-second bounds and is not used as ledger evidence. The official test uses a framed Viewer rather than the CLI. Ghostty rendering is outside SDK scope.

## Verification

The checksum-verified official Linux x86-64 binary passed the fresh run:

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

The stock PR #28 `official_report.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exits 2 with `inventory SHA-256 mismatch`. A diagnostic called its unchanged `report` function with the current inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and the fresh XML. It reported this case `partial` with all three identities passed. Removing each exact identity in turn from a copy of the XML made the strict gate fail and the diagnostic report `missing`. The two single-test class reports became empty; the raw test omission was reported as a missing required identity. This diagnostic is not the stock report and does not establish release conformance.
