# SESSION-03 handoff evidence

## Resume point

Resumed the uncommitted `task/02-session` worktree. Prior evidence was retained; no prior successful Core run or focused suite was repeated until after the final source changes. No commit was created, and no other worktree or pre-existing process was touched.

## Review findings

The inherited independent review listed four findings in `session-03-final-review.md`:

1. **Deadline expires before write.** The existing monotonic deadline check in `RequestWrite.start()` rejects expired calls at the transport boundary. The deterministic `expiredDeadlineDoesNotStartWriteWhileTimeoutDeliveryIsDelayed` regression is included in the passing session suite.
2. **Caller cancellation and routed replies.** `callInternal` checks the caller job before recovery. The transport-local cancellation concern was inspected against `writeRequest`, which converts transport exceptions to `SessionException` while preserving caller cancellation by checking the active caller job. The `routedRpcErrorWinsOverTransportLocalCancellation` and `callerCancellationWinsOverRoutedRpcErrorAndWriteIoFailure` tests pass.
3. **Failed-connect cleanup.** The handshake failure remains primary. Cleanup exceptions/errors are suppressed. A previously untested reader-close race could lose an `Error` suppressed on a competing reader terminal cause; failed-connect cleanup now transfers those reader cleanup failures without duplicating throwable instances. `failedConnectPreservesReaderCleanupFailureWhenHelloWriteAlsoFails` exercises a reader-close `AssertionError`; repeated cleanup failures are covered by `failedConnectPreservesHandshakeFailureWhenCleanupAlsoFails`.
4. **Dropped-response fixture race.** The fixture publishes the target ID before forwarding the request and uses a volatile field. Its focused write/read regression and isolated Core side-effect test pass.

The first independent read-only reviewer assessed deadline and fixture as fixed, and identified the reader cleanup `Throwable` race. A second independent reviewer confirmed the deadline and fixture behavior, then found that cleanup `Error`s could override caller cancellation and the original connect failure, `connect()` could return a closed session, and the reader-close failure snapshot could race. Three regression tests reproduced those defects and passed after the fix. Close failures are now recorded under their serialization lock. The final independent reviewer found all eight findings fixed and no new observable lifecycle or pending-request regression. See [final review](session-03-final-review.md) and [round-two Red and Green evidence](session-03-handoff-round2-red-evidence.md).

## Red and Green

- The inherited reader-close suppression test failed before the fix: `failedConnectPreservesReaderCleanupFailureWhenHelloWriteAlsoFails` expected `[hello write failed, reader close failed, connect close failed]`, but observed `[connect close failed, hello write failed]`; the reader's close failure was absent. See `session-03-handoff-cleanup-red.log`.
- The failed-connect cleanup regressions passed, including the reader-close `AssertionError` case. The three new cleanup/cancellation/connect regressions passed. The complete focused session suite and full project check passed after the latest source changes.
- The user-visible failure behavior remains: preserve the original handshake failure; retain cleanup failures as suppressed; do not convert cleanup into a successful outcome or retry an RPC.

## Verification

- Focused session suite: `nix develop --command ./gradlew jvmTest --tests dev.herdr.sdk.session.HerdrSessionTest --tests dev.herdr.sdk.session.HerdrSessionLifecycleTest --tests dev.herdr.sdk.session.HerdrSessionConnectCleanupTest --tests dev.herdr.sdk.session.HerdrSessionCancellationTest --tests dev.herdr.sdk.session.HerdrSessionCoreInteropTest --no-daemon` passed. See `session-03-handoff-focused.log`.
- Full gates: `nix develop --command ./gradlew check --no-daemon` passed, including `detekt`, ktlint, JVM tests, and all configured test targets. See `session-03-handoff-check.log`.
- Isolated pinned Core v0.1.23: `python3 scripts/build-03/lifecycle.py --ready-timeout 15 --command-timeout 180 --workload-command nix develop --command ./gradlew jvmTest --tests dev.herdr.sdk.session.HerdrSessionCoreInteropTest --no-daemon` passed all 3 tests. The runner observed the Core PID exit after server stop. See `session-03-handoff-core.log`.
- Final `git diff --check` passed before the latest doc-only evidence write.

## Status

SESSION-03 acceptance is complete. The focused suite, full Gradle gates, isolated Core run, and final independent review pass. The worktree remains uncommitted.
