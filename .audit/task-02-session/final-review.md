# Session remediation review

## Inherited findings and repairs

A fresh read-only `pstack:thermo-nuclear-review-subagent` review found no remaining production correctness, security, or regression finding. It confirmed that the inherited fixes are present:

- The RPC timeout encloses registration, serialization, writing, and response wait.
- Request encoding occurs outside `stateLock`; the mode is checked before writing.
- The hello switch marker is consumed while routing the matching response.
- Response IDs, error codes, and hello generations require canonical JSON integer tokens and fit their target types.
- Tests await an explicit transport-close signal rather than sampling a racing Boolean.
- The two ktlint violations in `HerdrSessionCoreInteropTest.kt` are corrected.

## Deterministic Red and Green evidence

- Integer token RED: `red-review-findings.log` records that the malformed response was accepted and the call completed with `{}`. `green-remediation-regressions.log` passes the malformed-token cases after the parser change.
- Hello marker RED: with the old response-routing implementation temporarily restored, `red-hello-marker.log` reports `duplicateHelloIdInReadAheadDoesNotReuseTheSwitchMarker[jvm] FAILED` at the assertion that the reader must not close before consuming read-ahead bytes. `green-remediation-regressions.log` passes the same-read duplicate-ID test, followed by a framed RPC.
- Deadline RED: with the old timeout placement temporarily restored, `red-request-deadline.log` reports `TimeoutCancellationException` at the test's 500 ms outer bound. The request was held on the registration mutex beyond its 30 ms deadline. The fixed implementation passes the same check without writing that request.
- Full gate GREEN: `full-check-remediated.log` records `BUILD SUCCESSFUL` for `nix develop --command ./gradlew check --no-daemon`.
- Pinned Core GREEN: `pinned-core-remediated.log` records a passing isolated Core v0.1.23 framed `hello` and `terminal.list` test. The lifecycle runner also reports `server.status PID exited after server stop`.

## Remaining review and scope

A second read-only reviewer examined the deterministic deadline and hello-marker tests and found them adequately targeted. It confirmed the tests fail with the corresponding pre-fix implementations and pass with the current fixes.

SESSION-01/02/03 remain unchecked in `docs/progress/02-session.md`. Plain-mode notification delivery, discovery equality against the pinned Core, fresh reconnect behavior, and state-changing unknown-outcome handling remain open. No commit was created. No other worktree was modified.