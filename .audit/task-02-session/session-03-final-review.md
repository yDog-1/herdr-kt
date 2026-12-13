# SESSION-03 review history

## Prior review on `ba16eef`

The final independent correctness review ran against the uncommitted diff based on `ba16eef`. The reviewer independently passed the 22 session and lifecycle tests. The full Gradle check and isolated pinned-Core interop run also passed. SESSION-03 remains unchecked because the reviewer reproduced four medium-severity gaps.

## Findings that remain open

1. **A deadline can expire before write but the RPC can still start writing.** The current guard checks coroutine cancellation state, not elapsed monotonic time. If timeout delivery is delayed, `file.write` can enter the transport after its one-millisecond deadline. Record a monotonic deadline and check it immediately before the write. Add a deterministic regression that delays timeout delivery.
2. **Caller cancellation and an already-routed reply do not have consistent precedence.** With a routed Core `-32602` response, caller cancellation followed by an I/O error can surface `RpcException` instead of caller cancellation. A transport-local `CancellationException` while the caller is still active can discard the same routed reply and surface `RpcOutcomeUnknownException`. Check caller cancellation before accepting the reply. Distinguish cancellation of the call from cancellation reported by the transport. Test both cases.
3. **Connection cleanup can mask the original handshake failure.** If the hello write fails and both transport-close attempts fail, `connect()` reports only the last close error. Preserve the handshake failure and attach cleanup errors as suppressed exceptions.
4. **The pinned-Core reply-drop fixture has a race.** `DropRpcResponseTransport` publishes the target response ID only after `delegate.write` returns, while the reader reads it without synchronization. A fast delegate can deliver the response before the ID is visible, so the fixture may pass the response instead of dropping it. Publish the target ID before forwarding the terminating newline and make the reader observe it safely. Rerun the isolated Core test.

## Verified evidence

- `nix develop --command ./gradlew check --no-daemon` passed on the final reviewed source revision. See `session-03-check.log`.
- The isolated official Core v0.1.23 run passed all three `HerdrSessionCoreInteropTest` cases. It verified the file contents after a dropped `file.write` response and completed a later `server.status` call. See `session-03-core-dropped-reply.log`.
- The local focused session and lifecycle tests passed. See `session-03-targeted-final.log`.
- The reviewer found no further gap in fresh hello capabilities and IDs, no replay, late or duplicate responses, or explicit close retry for an established session.
- The independent comment review found no actionable findings.

## Final post-fix review

The final independent read-only reviewer inspected the latest source, tests, Core fixture, and run logs. The reviewer found all eight findings fixed and no new lifecycle or pending-request regression.

- The monotonic deadline is checked before writing, and a call that has not started writing keeps its timeout behavior.
- Caller cancellation wins over timely replies and cleanup errors. Transport-local cancellation remains distinct.
- Failed connect keeps the handshake failure primary and preserves each cleanup throwable. The transport close lock protects both attempts and failure history.
- The Core drop fixture publishes its target ID before forwarding bytes and uses synchronization.
- `connect()` checks that the session remains open after hello before it returns.
- Late replies, duplicate replies, pending-slot release, reconnect freshness, and no-replay behavior remain covered.

The final reviewer reports no blocking defect. See `session-03-handoff-round2-green.log` for the new regressions, `session-03-handoff-focused.log` for the full session suite, `session-03-handoff-check.log` for `./gradlew check`, and `session-03-handoff-core.log` for the isolated Core v0.1.23 run. Core interop passed all three tests with no skips. The comment review had no actionable findings after the two KDoc blocks were shortened.

## Final state

The assigned worktree remains uncommitted. No other worktree or pre-existing process was touched. SESSION-03 acceptance tests, full checks, isolated Core interop, and independent review passed.
