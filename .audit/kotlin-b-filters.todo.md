# kotlin-b-filters todo

Goal: pick the next unfulfilled high-value B row group from `docs/inventory/kotlin-b-plan.md`, verify it against the pinned Core by TDD, record an assertion-by-assertion mapping, and leave every B row open. No commit, no other worktree.

Kickoff bar (overrides): TDD against the pinned Core `/tmp/herdr-core-official-0123.V2SilE/herdr-core` (SHA-256 10efdba0...), compare each assertion with the actual upstream assertion and probe suspicious claims with the binary, avoid flaky time-dependent assertions, isolated HOME/XDG/HC_SESSION, deadline-bounded reads, stashed frame reads, idempotent `server stop`, assertion-level mapping recorded, B rows stay open, one independent different-model review, mutation evidence, repeated jvmCoreTest, Gradle check, no commit.

Playbook: feature (poteto-mode `playbooks/feature.md`), steps copied verbatim from the previous unit in this worktree.

- [x] 0. Baseline: HEAD 6914b73, pinned binary sha256 10efdba0..., `jvmCoreTest` green and `check` state recorded before any edit.
- [x] 1. Trace: choose the next unfulfilled group from the plan, read the pinned upstream rows, `src/events.rs`, `src/api/doc.rs`, and the committed `events.subscribe` schema.
- [x] 2. Probe each planned assertion by hand against the pinned binary in an isolated tree; keep scripts and raw replies.
- [x] 3. Design: data shape named first (one subscribe filter model, one test per pinned row), no sleeps or wall-clock thresholds.
- [x] 3a. Throughput checkpoint that is single-writer: blocking first steps are the probe, five disjoint test methods in one class, `n/a: no fan-out` because the subject is one binary and the files are per test, and `n/a: shared mutable state` beyond the sibling audit files below is none. The implementation is one worker (the parent), with the review separation supplied by the independent reviewer.
- [x] 4. Implement the Kotlin tests directly (single-writer unit; independent review supplies the review separation).
- [x] 5. Probe-first green: the first Kotlin run passed 7/7 because every expectation was measured against the binary first, so there was no wrong-expectation RED. The mutation set is the failure evidence instead (33/33 at the final head).
- [x] 5a. Mutation set: 37 mutations, one per key assertion, each fails its named test at an assertion.
- [ ] 6. skip: rebase and commit are forbidden by the kickoff.
- [ ] 7. skip: design follows the established pattern of the previous four units.
- [ ] 8. skip: no PR; the kickoff forbids commits.
- [x] 9. Independent review on a different model, read-only (`openai/gpt-6.2-sol`): 2 should-fix, 5 notes, both rows judged assertion-faithful.
- [x] 9a. Applied the accepted findings: pinned `HC_FOREGROUND_MS`, asserted the m3 fact kind, `JsonNull` channel check, named document, id comment, helper messages. F7 recorded as pre-existing and neutralised by the explicit pin.
- [x] 10. Record the assertion-level mapping in `docs/inventory/kotlin-b-plan.md`; every B row stays open.
- [x] 11. Gates at the final head: repeated `jvmCoreTest`, `./gradlew check`, all mutations fail their named test.
- [x] 12. Confirmed no commit (HEAD 6914b73), only `docs/inventory/kotlin-b-plan.md` and `PinnedCoreEventsContractTest.kt` changed, B rows still open, other worktrees untouched.
