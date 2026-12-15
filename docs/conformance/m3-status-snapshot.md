# Pinned M3 status and snapshot evidence

Core commit `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/m3.rs`:

- `status_words_and_turns_are_kept_exactly_and_reset_on_exit` has a typed `terminal.get` witness in `PinnedCoreOfficialM3StatusProofTest.typedStatusKeepsWordsAndTurnsAndResetsOnExit`. The existing `PinnedCoreEventsContractTest.statusWordsAndTurnsAreKeptExactlyAndResetOnExit` checks raw JSON separately. The official evidence maps the typed witness, not the raw test.
- `events_arrive_in_order_after_a_snapshot` remains unmapped. The existing `PinnedCoreSessionContractTest.eventsArriveInOrderAfterTheSnapshot` observes raw notifications, not the complete requested typed sequence after a pre-existing snapshot. Historical candidate `3035b018` does not provide that typed sequence. Neither partial observation proves the full typed ordering.

Run the pinned suite with `python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon --rerun-tasks`, then run `python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest`. The official reporter from PR #28 can evaluate `scripts/conformance/official-evidence.json` against those results. Its nonzero exit also reflects unrelated unmapped cases.
