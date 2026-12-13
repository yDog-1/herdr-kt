# SESSION-03 resumed task

Goal: independently review the uncommitted SESSION-03 diff, fix the inherited findings and any new review findings with test-first changes, run all Gradle gates and isolated pinned Core, record evidence and remaining gaps, and do not commit or touch other worktrees/processes.

## Bug-fix playbook

- [ ] Reproduce it yourself on the matching surface via the driver skill (Non-negotiables), even when a debug or instrumentation protocol says to ask the user to reproduce.
- [ ] Binary-search the cause. Form the candidate hypotheses, then rule them out until one survives. Seed them with a trace of the affected subsystem and the **why** skill for regression history.
- [ ] Plan the fix. If it crosses a function boundary, `architect` first. Delegate implementation to a subagent using your configured bug-fix model (default in poteto-mode's Models section) with a specific scope.
- [ ] Verify on the same surface. The original repro now passes. "Inconclusive" or wrong-surface is not a pass. Flag it.
- [ ] Stage the commits so the failing repro lands before the fix in git history. See the **tdd** skill for the failing-test-first cadence when the bug has a cheap local test path.
  - skip: User explicitly forbids commits; keep Red/Green logs and tests in the uncommitted worktree.
- [ ] Run **Opening a PR**.
  - skip: User explicitly forbids commits and did not request a PR.

## Current run sequence

- [x] Confirm resume state, assigned worktree, and inherited logs; do not repeat already completed checks without a reason. Checkpoint pointer was missing; inspected the provided SESSION-03 continuation artifacts and actual worktree state.
- [x] Run no-comments review on the current diff. Report: four actionable wording/suppression items, recorded in the continuation trail.
- [ ] Obtain independent read-only correctness review, explicitly checking all four inherited findings and cleanup `Throwable`/suppressed-exception behavior.
  - First reviewer stopped before replying; no verdict counted. A fresh focused reviewer is running.
- [ ] Add deterministic regression tests and capture Red for accepted findings.
- [ ] Implement minimal fixes and capture Green.
- [ ] Run focused session tests, full `./gradlew check`, and isolated pinned-Core interop.
- [ ] Update evidence and checklist honestly; keep SESSION-03 unchecked if any mandatory gap remains.
- [ ] Inspect diff/status and confirm no commit and no other-worktree/process actions.
- [ ] Apply accepted comment-audit corrections after independent correctness review.
- [x] Obtain independent read-only correctness review, explicitly checking all four inherited findings and cleanup `Throwable`/suppressed-exception behavior. Three inherited findings passed; failed-connect cleanup has a cancellation gap; two new cancellation/suppression bugs reported.
- [ ] Add deterministic regression tests and capture Red for accepted findings.
