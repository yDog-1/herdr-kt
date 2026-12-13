# EVENT-02 task checklist

Goal: verify subscription termination, lost events, and resynchronization after reconnect for
`events.subscribe`, and check connection use in plain and framed modes as the pinned contract
requires (Core v0.1.23 at `d21484342a1431b018f41e753b328ad049983649`, binary `10efdba0…`).

Feature playbook steps.

- [x] 1. Trace the affected subsystem (event sources, ChannelStream close path, session
  notification queue, pinned `events.rs`/`server.rs`/wire spec, upstream `m3.rs`, `docs.rs`).
- [x] 2. Architect: name the data shapes (termination end type, plain-connection rule, backlog
  limit) before code.
- [x] 3. Throughput checkpoint.
  - Blocking first steps: the termination types and the session's ownership rule, because tests
    cannot name behavior that has no type.
  - Independent workstreams: none that write; event sources, session, and docs are coupled files.
  - Shared mutable state: one owner, this worktree.
  - Smallest safe decomposition: one owner.
- [x] 4. Red: write the tests, record the failing run.
- [x] 5. Green: implement the typed end, plain-connection refusal, and the public backlog limit.
- [x] 6. Wire probe of the pinned binary: Core restart seq reset, plain connection ignoring calls
  after subscribe, framed CLOSE echo, connection end.
- [x] 7. Real Core interop: framed RPC beside a live subscription, plain subscription, termination,
  fresh session resync.
- [x] 8. Mutation check: each new behavior's test must fail when that behavior is removed.
- [x] 9. Full `./gradlew check`.
- [x] 10. Independent review by a subagent on another model that did not write the change.
- [x] 11. Evidence log, second review on the fixed head, and EVENT-02 checklist update.
- [ ] skip: commit (kickoff: コミットしない). Leave every item above green in the worktree diff.
