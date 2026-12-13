# SESSION-03 review follow-up Red

Command:

```sh
nix develop --command ./gradlew jvmTest \
  --tests dev.herdr.sdk.session.HerdrSessionConnectCleanupTest.failedConnectPreservesWriteFailureWhenShutdownThrowsError \
  --tests dev.herdr.sdk.session.HerdrSessionConnectCleanupTest.connectDoesNotReturnAfterTransportClosesDuringHelloWrite \
  --tests dev.herdr.sdk.session.HerdrSessionCancellationTest.callerCancellationWinsOverCleanupErrorDuringWrite \
  --no-daemon
```

All three new regressions failed before the production fix.

```text
callerCancellationWinsOverCleanupErrorDuringWrite: expected CancellationException, got AssertionError
connectDoesNotReturnAfterTransportClosesDuringHelloWrite: expected SessionException, but connect completed with a HerdrSession
failedConnectPreservesWriteFailureWhenShutdownThrowsError: expected RpcOutcomeUnknownException, got AssertionError: shutdown failed
3 tests completed, 3 failed
```

The full Gradle output is in `session-03-handoff-round2-red.log`. The individual JUnit assertion details are in `build/test-results/jvmTest/TEST-dev.herdr.sdk.session.HerdrSessionCancellationTest.xml` and `TEST-dev.herdr.sdk.session.HerdrSessionConnectCleanupTest.xml` from that run; later runs may replace those XML files.

## Green and gates

The three targeted regressions passed after the implementation change. See `session-03-handoff-round2-green.log`.

The complete focused session suite passed. `nix develop --command ./gradlew check --no-daemon` passed, including Detekt, ktlint, and all configured tests. The isolated Core v0.1.23 lifecycle run passed all three interop tests and confirmed the Core process exited after shutdown. See `session-03-handoff-focused.log`, `session-03-handoff-check.log`, and `session-03-handoff-core.log`.

The final independent reviewer found all eight findings fixed and no new lifecycle or pending-request regression. See `session-03-final-review.md`. SESSION-03 acceptance is complete.
