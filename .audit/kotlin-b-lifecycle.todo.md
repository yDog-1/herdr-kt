# kotlin-b-lifecycle todo

Goal: pick the next unfulfilled high-value B row group from `docs/inventory/kotlin-b-plan.md`, verify it against the pinned Core by TDD, record an assertion-by-assertion mapping, and leave every B row open. No commit, no other worktree.

Kickoff bar: TDD against the pinned Core `/tmp/herdr-core-official-0123.V2SilE/herdr-core` (SHA-256 10efdba0...), compare each assertion with the actual upstream assertion and probe suspicious claims with the binary, avoid time-dependent assertions and pin the intervals that are needed, isolated HOME/XDG/HC_SESSION, deadline-bounded reads, stashed frame reads, idempotent `server stop`, assertion-level mapping recorded, B rows stay open, one independent different-model review, mutation evidence per assertion, repeated jvmCoreTest, Gradle check, no commit, no other worktree touched.

Playbook: feature (poteto-mode `playbooks/feature.md`), steps copied from the previous unit in this worktree.

- [x] 0. Baseline: HEAD 52042e1, pinned binary sha256 10efdba0..., `jvmCoreTest` 42/42 green before any edit (`.audit/kotlin-b-lifecycle.baseline.log`).
- [x] 1. Trace: choose the next unfulfilled group from the plan (the `lost`, `restarted`, `keep`, `size`, `foreground`, `title` events), read the pinned upstream rows, `src/events.rs`, `src/keep.rs`, `src/viewers.rs`, `src/foreground.rs`, `src/api.rs`, and the wire event table.
- [x] 2. Probed every planned assertion by hand against the pinned binary in isolated trees with deadline reads; scripts and raw replies in `.audit/kotlin-b-lifecycle/probes/` (`probe1`-`probe6`).
- [x] 3. Design: data shape named first (one terminal-record event model, one test per pinned row), no sleeps or wall-clock thresholds beyond the pinned intervals.
- [x] 3a. Throughput checkpoint: blocking first steps are the probe; sibling test methods in one events class, split when the class grew past detekt's limit, `n/a: no fan-out` because the subject is one binary and the file is shared; `n/a: shared mutable state` beyond the per-test isolated trees is none. One worker (the parent) owns the diff; the independent reviewer supplies the review separation.
- [x] 4. Implemented the Kotlin tests directly (single-writer unit; independent review supplies the review separation, as in the four previous units).
- [x] 5. Probe-first green: the first run passed 7/7 because every expectation was measured first, so there was no wrong-expectation RED. Mutation set: 53 mutations, one per key assertion, each fails its named test at an assertion.
- [ ] 6. skip: rebase and commit are forbidden by the kickoff.
- [ ] 7. skip: design follows the established pattern of the previous four units.
- [ ] 8. skip: no PR; the kickoff forbids commits.
- [x] 9. Independent review on a different model (`openai/gpt-6.2-sol`, read-only): 3 should-fix, 6 notes, verdict accept as wire evidence with the rows open.
- [x] 9a. Applied all three should-fix findings (dropped the racy lost-record read from the restart test and put the null-pid read where a broken shell forces it; corrected four attribution cells; rewrote the pin paragraph) plus the SHELL pin and the bounded-read assertions. Splitting the keep test in two and the class in two was forced by detekt's LongMethod and LargeClass, not by review.
- [x] 10. Recorded the assertion-level mapping in `docs/inventory/kotlin-b-plan.md`; every B row stays open.
- [x] 11. Gates at the final head: repeated `jvmCoreTest`, `./gradlew check`, all mutations fail their named test.
- [x] 12. Confirmed no commit, only the expected files changed, B rows still open, other worktrees untouched.
