# SESSION-03 continuation evidence

## Contract

- Pinned Core: `v0.1.23`, commit `d21484342a1431b018f41e753b328ad049983649` (`upstream.lock`).
- Wire contract: pinned `schema/README.md` SHA-256 `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`; every reconnect is a new session and must not reuse session/channel/capability/credit state (`docs/spec/protocol.md`).
- Reliability contract: shutdown is idempotent, pending calls/streams are released, no automatic retry without explicit contract, and state-changing operations with uncertain delivery must not be blindly retried (`docs/spec/security.md`).
- Test requirements: deterministic timeout/cancellation tests, independent evidence for Core behavior, and no skipped mandatory checks reported as passing (`docs/spec/testing.md#test-driven-development`).

## Test-first units

- **Red, timeout and disconnect classification:** Added tests using state-changing methods `file.write` and `doc.set`. The first focused run failed exactly because the SDK returned the old cancellation/connection errors instead of the required typed result:
  - timeout: `expected: <RpcOutcomeUnknownException> but was: <TimeoutCancellationException>`
  - disconnect: `expected: <RpcOutcomeUnknownException> but was: <SessionException>`
  See `session-03-red-focused.log` and the failure XML observed during that run.
- **Green:** Implemented a typed `RpcOutcomeUnknownException`, set a per-call `requestMayHaveBeenSent` flag immediately before the first write, map post-write deadline/connection failures to that exception, and preserve caller cancellation using `currentCoroutineContext().ensureActive()`. The call's `finally` still removes its waiter under `NonCancellable`; the transport writer still serializes bytes and closes on partial write. No retry path was added.
- **Red, caller cancellation during write:** The held-write test failed while the write catch wrapped cancellation: `callerCancellationDuringWriteRemainsCancellationAndClosesTransport ... FAILED ... RpcOutcomeUnknownException`, rooted in the caller's `JobCancellationException`. See `session-03-write-cancel-red.log`.
- **Green, caller cancellation during write:** The writer rethrows the original `CancellationException` after idempotent non-cancellable shutdown. The focused test passed; it verifies cancellation remains cancellation, the transport closes safely, and no second request is sent. See `session-03-write-cancel-green.log`.
- **Red, caller cancellation plus I/O failure:** A transport that converts cancellation during a blocked write into `IOException` returned `RpcOutcomeUnknownException` rather than the caller's cancellation. See `session-03-write-cancel-io-red.log`.
- **Green, caller cancellation plus I/O failure:** The session rechecks caller activity before mapping a `SessionException`; the final full suite passes this regression.
- **Red, deadline during serialization:** A large valid JSON-RPC request and 1 ms deadline reached the transport after the deadline, yielding `RpcOutcomeUnknownException`. The regression is in `session-03-serialization-deadline-red.log`.
- **Green, deadline during serialization:** A final activity check after serialization and immediately before write registration preserves the pre-write timeout and emits no request; included in the final passing `check` run.
- **Red, correlated reply races write failure:** When a scripted peer delivered and routed a correlated `-32602` before the transport raised an I/O error, the caller saw `RpcOutcomeUnknownException`. See `session-03-write-reply-red.log`.
- **Green, correlated reply races write failure:** `writeRequestAndAwait` returns an already-routed successful result or Core `RpcException` instead of replacing it with a write failure. Its focused run passed; see `session-03-write-reply-green.log`.
- **Red, failed shutdown:** A close error replaced the primary unknown outcome. See `session-03-close-failure-red.log`.
- **Green, failed shutdown:** Termination preserves the request outcome, cancels the reader, and a later explicit `close()` retries transport shutdown. The final full suite passes this regression.
- **Reconnect freshness:** `HerdrSession.connect` already creates a separate session for each transport. `HerdrSessionLifecycleTest.reconnectNegotiatesFreshSessionState` verifies the second connection receives its own `hello.features`, starts request IDs afresh, routes a new response, and does not replay the first session's timed-out `file.write`. The targeted run passed (`session-03-reconnect-green.log`); the same test passed on the baseline, so it records existing behavior rather than a missing implementation.
- **Cancellation and cleanup:** Caller cancellation after the state-changing call begins writing remains a `CancellationException`, causes no SDK resend, and does not prevent a subsequent call. The existing one-slot test also confirms an unknown timed-out call releases the waiter slot; late responses do not complete another call. Partial write failures are now reported as unknown and close the unusable transport.

## Verification

- `nix develop --command ./gradlew jvmTest --tests dev.herdr.sdk.session.HerdrSessionTest --tests dev.herdr.sdk.session.HerdrSessionLifecycleTest --no-daemon` passed the final focused session/lifecycle suite. See `session-03-targeted-final.log`.
- `nix develop --command ./gradlew check --no-daemon` passed after all changes, including Detekt, ktlint, and all configured test targets. See `session-03-check.log`.
- `python3 scripts/build-03/lifecycle.py --ready-timeout 15 --command-timeout 180 --workload-command nix develop --command ./gradlew jvmTest --tests dev.herdr.sdk.session.HerdrSessionCoreInteropTest --no-daemon` passed against isolated official Core v0.1.23. The new `file.write` integration test drops the actual Core response, observes `RpcOutcomeUnknownException`, verifies the temporary file contains the requested bytes, and successfully calls `server.status` without replay. The lifecycle runner observed the Core PID exit after shutdown. See `session-03-core-dropped-reply.log`.
- Independent correctness review: the final reviewer independently passed 22 session and lifecycle tests and found four medium-severity gaps. They are recorded in [the final review](session-03-final-review.md). The comment/docstring review found no actionable findings.

## Limits

The deterministic scripted peer controls cancellation, disconnect, pre-write deadlines, late replies, cleanup failures, and response/write races. The isolated Core test observed `file.write` change a temporary file before the response was dropped. It does not establish Core behavior for every state-changing RPC or certify Core internals.

## Handoff continuation

The previous final review's four findings were independently rechecked. The deadline guard, response-drop fixture, and ordinary caller cancellation/timely-reply precedence tests pass. Failed-connect cleanup preserves reader-side cleanup errors, and the follow-up fixes preserve cancellation against cleanup `Error`s, preserve connect failures, reject a closed session after hello, and collect close failures under their lock. The new regressions passed. The focused suite, full Gradle gates, and isolated Core run pass on the latest source. The final independent review found no remaining lifecycle or pending-request regression. See [handoff evidence](session-03-handoff-evidence.md), [round-two Red and Green evidence](session-03-handoff-round2-red-evidence.md), and [final review](session-03-final-review.md).
