# Pinned M3 terminal filters

At Core commit `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/m3.rs::filters_pick_terminals_by_address_or_label` subscribes to terminal B by address and terminal A by label, checks the label snapshot, receives an event for each selected terminal, and expects `not_found` for `t99`.

`PinnedCoreM3TerminalFiltersTest.typedFiltersSelectTerminalByAddressOrLabel` exercises the typed SDK against the pinned binary. Both snapshots contain the selected terminal. The test releases A, observes its working status through the label filter, then releases B and observes its working status through the address filter. A second gated A status follows B and confirms the label subscription filtered B. The address subscription receives B after A, confirming it filtered A. The test checks the typed RPC error kind for `t99`.

## Verification

`python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks` passed. `python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest` passed. An earlier full run failed in the unrelated `ChannelCreditTest.givesUpOnACreditWriteThatCannotComplete`; the fresh rerun passed.

The unmodified PR #28 reporter at `07f6910a` exited `2` with `inventory SHA-256 mismatch`. Calling its `report` function with the current inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and only `build/test-results/jvmCoreTest` changed this case from `unmapped` with the base mapping to `passed` with the new mapping. Other cases remain unmapped. The canonical inventory and reporter are unchanged.
