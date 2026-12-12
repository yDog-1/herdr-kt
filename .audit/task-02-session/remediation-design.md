# Session review remediation design

## Inherited operational state

The resumed task worktree is `task/02-session`. Its uncommitted source work and prior evidence are confined to `/home/ydog-1/.local/share/ghq/github.com/yDog-1/herdr-kt.task-02-session`. The resume locator returned `kind: missing`; the final review and audit files supplied the checkpoint. No other worktree is to be touched. The user requested no commit.

## RED evidence

The non-canonical integer-token regression suite fails on the existing implementation. The targeted Gradle run reports `rejectsNonIntegerJsonNumberTokensForIdsErrorsAndGeneration[jvm] FAILED` and `2 tests completed, 1 failed`. The hello marker test currently passes once, so its race still needs repeated/deterministic reproduction before treating that test as Red evidence.

## Candidate shapes

1. **Deadline owns the whole request lifecycle.** Capture the timeout at `callInternal` entry and put registration, serialization/write, and response wait under that one deadline. Track the allocated ID only after successful registration so cancellation cleanup removes only owned state. Under the serialized writer, snapshot the current phase under `stateLock`, encode after releasing it, then verify the phase remains valid before transport write. This preserves the single reader and write ordering while removing serialization from the state critical section.
2. **Deadline is passed as a remaining duration.** Capture a monotonic deadline, pass it into registration and each write stage, recompute remaining time at every suspend point, and keep phase-specific encoders in a dual-format request representation. This expresses the deadline explicitly but adds repeated calculations and more states around partial registration and mode changes.

Choose shape 1. It puts one timeout boundary around the entire public operation and retains the current API. For hello switching, consume the matching one-shot marker under `stateLock` before parsing/handling that response; ordinary duplicate IDs then route through existing pending lookup behavior. At JSON boundaries, accept integer primitives only when their token content matches `-?(0|[1-9][0-9]*)` and fits the required range. Tests should exercise wire messages and observable session closure/results, not private helpers. Close assertions will wait on an explicit transport-close signal rather than sampling a racing Boolean.

## Scope boundary

Repair the four inherited findings and ktlint errors. SESSION-01/02/03 are broader acceptance items and must remain unchecked wherever evidence is incomplete, including plain notification delivery, discovery equality, reconnect freshness, remote cancellation semantics, and uncertain outcomes for state-changing methods.