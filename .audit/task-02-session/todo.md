# Feature playbook checklist

- [ ] Trace the affected subsystem.
- [ ] `architect` for the shape.
- [ ] **Blocking first steps.** Gates run before fan-out.
  - n/a: no external project gate blocks protocol implementation; codecs and byte transport are present at `a823a38`.
- [ ] **Independent workstreams.** Disjoint files, services, or layers parallelize. Shared writes serialize.
  - n/a: session, handshake, dispatcher, and lifecycle form one code-coupled feature and share one protocol stream.
- [ ] **Shared mutable state.** Default to splitting the target (the **separate-before-serializing-shared-state** principle skill). Serialize only for real invariants.
  - Single session owns the reader, serialized writes, and pending-request map; concurrent callers share that live connection by design.
- [ ] **Smallest safe decomposition.** If one worker is best, name why.
  - One owner: test and implementation must change together, and every protocol transition mutates the same read-ahead/session state.
- [ ] Delegate implementation and verify each test-first unit.
- [ ] Verify on the matching surface.
- [ ] Rebase into small, ordered commits. Stack follow-ups.
  - skip: user explicitly requested no commits.
- [ ] If the design is contested, `interrogate` before shipping.
  - n/a: select the minimal typed dispatcher; no competing architecture needed for this constrained scope.
- [ ] Run **Opening a PR**.
  - skip: user explicitly requested no commit and did not request a PR.

## Throughput checkpoint

- **Blocking first steps:** Confirm codec/transport APIs, pinned Core contract, test isolation, and session boundaries before editing.
- **Independent workstreams:** n/a; plain and framed modes share one dispatcher and handshake boundary.
- **Shared mutable state:** One reader owns decoding and response routing; a mutex owns writes; pending IDs are bounded and removed on completion, timeout, cancellation, and close.
- **Smallest safe decomposition:** One implementation owner and isolated independent review; splitting session logic would create concurrent edits to the same lifecycle.

## Progress

- [ ] Read exact pinned source and SHA for hello and basic communication tests.
- [x] Add observable session tests and capture Red evidence.
- [x] Implement minimum session/handshake with bounded resources and cancellation.
- [x] Verify unit tests and isolated real pinned Core interoperability.
- [x] Independent correctness review; repair findings and rerun the review.
  - First fresh review found no source issues. Deterministic RED tests were then added for the deadline and hello-marker fixes. A second fresh review is running against those tests.
- [x] Update SESSION checklist with verified evidence and explicit blockers.

## Open gaps

- [ ] Plain-mode incoming notification delivery, discovery equality against Core, fresh reconnect state, and state-changing unknown-outcome checks.

**SESSION-01/02/03 remain open** because their full acceptance evidence is incomplete, not because the inherited review findings remain unfixed.

## Session-pickup / bug-fix continuation

- [x] Read the prior trail and verify the assigned worktree state.
  - Resume pointer was missing; `.audit/task-02-session/final-review.md`, `test-evidence.md`, `initial-review.md`, `todo.md`, and the current diff establish the handoff state.
- [x] Reproduce every inherited review finding with a focused RED test or check.
  - Integer-token rejection failed with a malformed number accepted as `{}`. The deadline test failed at its 500 ms outer bound when registration was outside the timeout. The hello-marker test failed because the old implementation closed before consuming the read-ahead bytes. Logs are `red-review-findings.log`, `red-request-deadline.log`, and `red-hello-marker.log`.
- [x] Trace affected session state and sketch two fix shapes before implementation.
  - See `remediation-design.md`.
- [x] Apply minimal root-cause fixes and pass each focused check.
  - Focused session tests pass. The close assertion now awaits a close signal. Ktlint formatting is clean.
- [x] Run full checks and isolated pinned-Core interoperability.
  - `./gradlew check` passes. The isolated Core v0.1.23 framed session test passes and confirms server PID exit.
- [x] Run final fresh independent correctness review; address valid findings.
  - Both fresh read-only reviews found no remaining source issue. The latest review also accepted the deterministic regression test setups.
- [x] Record SESSION-01/02/03 remaining gaps truthfully; do not commit.
  - `docs/progress/02-session.md` leaves all three items open and lists the remaining evidence gaps.
- [x] Inspect the final diff and worktree state.
  - `git diff --check` passes. The task worktree remains uncommitted; no other worktree was modified.
