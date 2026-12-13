# SESSION-03 takeover

Goal: close the four unresolved findings from `.audit/task-02-session/session-03-final-review.md` in the existing task worktree, with deterministic red/green repros, root-cause fixes, complete reruns, pinned-Core isolation, and independent review. No commits; leave unverified scope unchecked.

## Bug-fix playbook

1. Reproduce it yourself on the matching surface via the driver skill (Non-negotiables), even when a debug or instrumentation protocol says to ask the user to reproduce. Ask the user only with a stated, specific reason the control surface cannot reach the target, and only after driving it as far as it goes. If it won't reproduce directly, synthesize the trigger, tighten conditions, or instrument until it fires.
2. Binary-search the cause. Form the candidate hypotheses, then rule them out until one survives. Seed them with a trace of the affected subsystem and the **why** skill for regression history. Each pass, take the split that cuts the most remaining problem space, get runtime evidence, eliminate. When program state is unclear, add instrumentation or logging and read it as the code runs. Don't guess. Drive a long or stubborn hunt with Claude Code's `loop` skill. Confirm the surviving *mechanism* with runtime evidence before step 3's `architect` or an `interrogate` fan-out.
3. Plan the fix. If it crosses a function boundary, `architect` first. Delegate implementation to a subagent using your configured bug-fix model (default in poteto-mode's Models section) with a specific scope.
4. Verify on the same surface. The original repro now passes. "Inconclusive" or wrong-surface is not a pass. Flag it. Unit tests show branch behavior, not bug absence.
5. Stage the commits so the failing repro lands before the fix in git history. See the **tdd** skill for the failing-test-first cadence when the bug has a cheap local test path. Skip it when the test would be expensive, integration-heavy, or unclear. This is the canonical **sequence-verifiable-units** principle skill, the failing test first and the fix on top.
6. Run **Opening a PR**.

**skip: no commits or PR requested; operator explicitly requires no commit, and task is not verified/approved for publication. Preserve red/green logs in working tree.**

## This task's steps

- [ ] Confirm facts from final review and inspect current tests/logs.
- [ ] Reproduce deadline-after-expiry write deterministically (red).
- [ ] Reproduce cancellation/reply precedence both directions (red).
- [ ] Reproduce failed-connect cleanup masking (red).
- [ ] Eliminate Core reply-drop fixture race (deterministic Core rerun).
- [ ] Architect state/ownership and minimum fixes before implementation.
- [ ] Apply fixes, rerunning each focused regression green.
- [ ] Run focused session/lifecycle suite and full Gradle check.
- [ ] Run pinned Core interop isolated; verify real side effect/no replay.
- [ ] Run independent correctness and no-comments reviews on final diff.
- [ ] Inspect final diff and status; leave SESSION-03 unchecked if any gate incomplete.
