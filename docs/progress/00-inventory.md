# Phase 0. Test and protocol inventory

Requires the selected Core and App revisions in [the upstream pin checklist](00-upstream.md). Read the [test policy](../spec/testing.md#official-test-inventory) and [wire contract inventory requirements](../spec/conformance.md#frame-event-and-capability-contracts).

- [ ] **INVENTORY-01** Enumerate and classify pinned Core and App tests. Record test IDs and individual exclusion reasons in the inventory.
  - Blocker: 433 Core cases remain `C-unreviewed`; they are mechanical candidates, not individually audited exclusions. The pinned `crates/herdr-core/src/api/run.rs` tests are individually audited: child environment identity replacement and resume-token filtering are server-side C behavior; long-output truncation is public `terminal.run` B behavior. Their exact decisions are generator overrides guarded by a regeneration fixture. The 13 App cases have individual review rationales. A/B cases have not been verified against Kotlin tests.
  - Evidence: [inventory instructions](../inventory/README.md), [generated per-test manifest](../inventory/official-tests.tsv), [App/CI audit](../inventory/app-ci-audit.md), and reproducible extractor [`generate.py`](../inventory/generate.py).
- [ ] **INVENTORY-02** Audit the pinned wire contract. Record applicable frame kinds and directions, event types, capability flags, and stream state transitions, separate from the RPC method inventory.
  - Blocker: the contract table is recorded, but its event/frame/state assertions and mappings have not been individually verified against the pinned implementation and Kotlin behavior.
  - Evidence: [wire contract inventory](../inventory/wire-contract.md), separate from the test manifest and OpenRPC inventory.
