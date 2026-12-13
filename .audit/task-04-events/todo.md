# EVENT-01 task checklist

Goal: expose and verify every public event in the pinned contract (Core v0.1.23 at
`d21484342a1431b018f41e753b328ad049983649`, runtime binary `10efdba0…`): typed
`events.subscribe`, initial snapshot, deltas, ordering, heartbeats, and unknown events kept.
EVENT-02 (termination, lost events, resync, plain vs framed compliance) stays out.

Feature playbook steps.

- [x] 1. Trace the affected subsystem (HerdrSession channel routing, generated RPC, ChannelStream, pinned wire spec + Core events source).
- [x] 2. Architect: name the data shape and the module boundary before code.
- [x] 3. Throughput checkpoint.
  - Blocking first steps: codegen binding for `events.subscribe` and the internal decoders it needs, because the typed API cannot compile before them.
  - Independent workstreams: none that write; the event layer, the session channel policy, and the surface checks share files.
  - Shared mutable state: one owner, this worktree. No fan-out for writes.
  - Smallest safe decomposition: one owner, because the diff is one feature across coupled files (generator, generated file, session, events package, checks).
- [x] 4. Red: write the tests before the implementation and record the failing run.
- [x] 5. Green: implement the typed event API, the event-channel credit, and the session channel policy.
  - Done for the subscription side: unknown-method `seq` no longer raises the event floor
    (`unknown-floor-red.log`, `unknown-floor-green.log`), a framed reply must name a channel
    (`framed-channel-red.log`, `subscription-green.log`), plain `channel:null` and an absent field
    both subscribe (`subscription-green-2.log`), and CREDIT is asserted per frame in UTF-8 bytes
    across 256 KiB of payload (`subscription-green-2.log`).
  - Done for the decoder: strict known-event fields, unknown params preserved, and one exact variant
    test per pinned type (`event-decoder-red.log`, `event-decoder-red-final.log`,
    `event-decoder-green.xml`, 30 tests). `EventSubscriptionTest` is 17 tests.
  - Done for review-2 D1 to D4: `machine` removed from terminal events, the subscription KDoc narrowed
    to the real bounds, the unknown-params evidence row corrected, and an oversized event line now
    fails as `SessionException` (`oversized-line-red.log`, `oversized-line-green.log`).
- [x] 6. Real Core interop test through `scripts/build-03/lifecycle.py` with isolated `HC_SESSION`/XDG and `TMPDIR=/tmp`.
- [x] 7. Wire probe of the pinned binary for heartbeat and notification shapes.
- [x] 8. Full `./gradlew check`.
- [x] 9. Independent review by a subagent that did not write the change.
  - `review.md` returned not ready. `review-2.md` closed findings 1 to 4 and raised D1 to D4; all four
    were fixed. `review-3.md` found no functional defect and raised two prose defects, D5 and D6, both
    fixed with its prescribed wording.
- [x] 10. Evidence logs and EVENT-01 checklist update (evidence README, `docs/progress/04-events.md`).
- [ ] skip: commit (the kickoff forbids committing).
- [ ] skip: EVENT-02 (the kickoff forbids starting it).
