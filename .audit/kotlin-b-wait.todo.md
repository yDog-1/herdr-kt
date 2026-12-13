# kotlin-b-wait todo

Goal: pick the next unfulfilled high-value B row group from `docs/inventory/kotlin-b-plan.md`, verify it
against the pinned Core by TDD, record an assertion-by-assertion mapping, and leave every B row open.
No commit, no other worktree.

Kickoff bar (overrides): TDD against the pinned Core `/tmp/herdr-core-official-0123.V2SilE/herdr-core`
(SHA-256 10efdba0...), compare each assertion with the actual upstream assertion and probe suspicious
claims with the binary, avoid flaky time-dependent assertions with the intervals pinned explicitly,
isolated HOME/XDG/HC_SESSION, deadline-bounded reads, stashed frame reads, idempotent `server stop`,
assertion-level mapping recorded, B rows stay open, one independent different-model review, mutation
evidence per assertion, repeated jvmCoreTest, Gradle check, no commit, no other worktree.

Playbook: feature (poteto-mode `playbooks/feature.md`), steps copied verbatim.

1. Trace the affected subsystem.
2. `architect` for the shape.
3. Write the throughput checkpoint as four todo items. A dimension that genuinely does not apply keeps
   its item with `n/a: <reason>` rather than being dropped:
   - **Blocking first steps.** Gates run before fan-out.
   - **Independent workstreams.** Disjoint files, services, or layers parallelize. Shared writes serialize.
   - **Shared mutable state.** Default to splitting the target; serialize only for real invariants.
   - **Smallest safe decomposition.** If one worker is best, name why.
4. Delegate code-writing to a subagent using the configured feature model with a specific scope ...
   (worktree rule) ... Commit liberally.
5. Verify on the matching surface.
6. Rebase into small, ordered commits. Stack follow-ups. Use the sequence-verifiable-units principle skill.
7. If the design is contested, `interrogate` before shipping.
8. Run **Opening a PR**.

- [x] 0. Baseline: HEAD 81a32a8, pinned binary SHA-256 10efdba04b80f46be9c13a68fc28f9293084456f778f60c49f1ed0e4e6eedbee, `jvmCoreTest` 51 tests, 0 failures, 0 skipped (`.audit/kotlin-b-wait/baseline-core.log`).
- [x] 1. Trace: pinned `crates/herdr-core/tests/m5.rs` (10 rows, `terminal.wait`), `tests/m4.rs::interrupt_reports_what_it_observed` and `::keys_follow_the_programs_keyboard_modes`, `src/wait.rs`, `src/api/waiting.rs`, `src/api.rs::terminal_send/terminal_keys/terminal_interrupt`, `src/input.rs` (quiet/settle/started windows, interrupt), and the committed `terminal.wait`/`send`/`keys`/`interrupt` schema.
- [x] 2. Probe every planned assertion by hand against the pinned binary in an isolated tree; keep the scripts and raw replies in `.audit/kotlin-b-wait/probes/`.
- [x] 3. Design: name the data shape first (one `WaitResult` observation per test, polled records over sleeps, no wall-clock threshold) and the test list before code.
- [x] 3a. Throughput checkpoint: blocking first step is the probe set, which finished before any Kotlin edit; independent workstreams `n/a: one test file, one binary, no fan-out`; shared mutable state `n/a: each test owns its own fixture tree, session and connections, and a background wait gets its own connection`; smallest safe decomposition is one worker writing one file, with the review separation supplied by the independent reviewer.
- [x] 4. Implement `PinnedCoreWaitContractTest.kt` directly (single-writer unit; independent review supplies the review separation).
- [x] 5. Probe-first green: expectations were measured against the binary first, so the mutation set is the failure evidence. First red run (`.audit/kotlin-b-wait/baseline-core.log` is the pre-edit state; the 6-test red is recorded in `.audit/kotlin-b-wait.green1.log` history) was a harness defect, not an expectation gap: the background helper joined the wait before the program was released, so every live wait timed out. Fixed by returning a joinable handle.
- [x] 5a. Mutation set: 57 mutations in `.audit/kotlin-b-wait/mutations/mutate.py`, 57/57 fail their named test at an assertion (`.audit/kotlin-b-wait.mutations.log`).
- [ ] 6. skip: rebase and commit are forbidden by the kickoff.
- [ ] 7. skip: the design follows the established pattern of the previous five units.
- [ ] 8. skip: no PR; the kickoff forbids commits.
- [x] 9. Independent review on `openai/gpt-6.2-sol`, read-only: 2 should-fix, 6 notes, no contradiction with upstream. Applied both should-fixes (the registration-grace claim now names the two waits that depend on it; three mutations added so the last assertion of three tests is proven reachable), the `deaf` message no longer claims the trap is the cause, and three open-column notes. Rejected nothing.
- [x] 10. Recorded the 12-row assertion mapping plus the schema-promised refusals in `docs/inventory/kotlin-b-plan.md`; every B row stays open.
- [x] 11. Gates at the final head: `jvmCoreTest` 64 tests 0 failures twice (`.audit/kotlin-b-wait.green4.log`, `green5.log`) after three earlier green runs, `./gradlew check` EXIT 0 (`.audit/kotlin-b-wait.check.log`), 60/60 mutations fail their named test at an assertion (`.audit/kotlin-b-wait.mutations.log`).
- [x] 12. Confirmed: HEAD still 81a32a8, no commit; changed files are `docs/inventory/kotlin-b-plan.md` (modified) and `src/jvmTest/kotlin/dev/herdr/sdk/conformance/PinnedCoreWaitContractTest.kt` (untracked); no other worktree touched; all 12 B rows still open.
