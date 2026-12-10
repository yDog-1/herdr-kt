# Phase 4. Events

Read the [wire protocol](../spec/protocol.md) and [wire conformance requirements](../spec/conformance.md#frame-event-and-capability-contracts).

- [ ] **EVENT-01** Expose and verify every public event in the pinned contract. Cover initial state, deltas, ordering, heartbeats, and unknown events.
- [ ] **EVENT-02** Verify subscription termination, lost events, and resynchronization after reconnect. Check connection use in plain and framed modes as the contract requires.
