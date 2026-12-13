# SESSION-03 continuation

Goal: Verify reconnect freshness and explicit unknown outcomes for RPCs that may have been applied before timeout/disconnect, while preserving cancellation, safe cleanup, and no automatic retries. Work only in `/home/ydog-1/.local/share/ghq/github.com/yDog-1/herdr-kt.task-02-session`; do not commit.

## Feature playbook checklist

- [ ] Trace the affected subsystem.
- [ ] `architect` for the shape.
- [ ] **Blocking first steps.** Gates run before fan-out.
  - n/a: existing codec/transport prerequisites and pinned Core contract are present; no external gate blocks session verification.
- [ ] **Independent workstreams.** Disjoint files, services, or layers parallelize. Shared writes serialize.
  - n/a: lifecycle, timeout mapping, and pending waiter cleanup share HerdrSession state and one transport.
- [ ] **Shared mutable state.** Default to splitting the target (the **separate-before-serializing-shared-state** principle skill). Serialize only for real invariants.
  - One HerdrSession owns the transport, reader, pending requests, and lifecycle; independent sessions must not share protocol state.
- [ ] **Smallest safe decomposition.** If one worker is best, name why.
  - One owner is appropriate because the tests and implementation change one connection state machine; independent review will be read-only.
- [ ] Delegate implementation and verify each test-first unit.
- [ ] Verify on the matching surface. "Inconclusive" or wrong-surface is not a pass. Flag it.
- [ ] Rebase into small, ordered commits. Stack follow-ups.
  - skip: user explicitly requests no commits.
- [ ] If the design is contested, `interrogate` before shipping.
  - n/a: contract leaves no retry policy choice; caller receives an explicit unknown outcome and the SDK does not retry.
- [ ] Run **Opening a PR**.
  - skip: user explicitly requested no commit and did not request a PR.

## Throughput checkpoint

- **Blocking first steps:** Confirm current session lifecycle, the pinned v0.1.23 wire reference and SHA, test isolation, and callback/cancellation behavior.
- **Independent workstreams:** n/a; same transport/session state and ordered TDD units.
- **Shared mutable state:** One receiver owns transport decoding and pending waiter completion; writer lock serializes frames; each `connect` constructs isolated phase, IDs, capabilities, queues, and credits.
- **Smallest safe decomposition:** One session implementation owner with read-only independent correctness review.

## Verifiable units

- [ ] Fresh connect: a second `HerdrSession.connect` performs a new hello and has its own IDs, hello/capabilities, notification queue, and close lifecycle; add test first and capture Red.
- [ ] Timeout after a request begins writing: return a typed outcome-unknown failure, do not retry or resend; preserve Core RPC errors and caller cancellation; test first and capture Red.
- [ ] Disconnect after a request begins writing: fail the pending caller with typed outcome-unknown and release waiters/resources; test first and capture Red.
- [ ] Pre-write timeout/cancellation and caller cancellation remain cancellation (not outcome-unknown), remove pending slots, and never retry; test first and capture Red.
- [ ] Run targeted tests per unit, then full check and isolated pinned-Core check where applicable.
- [ ] Obtain independent read-only review; address findings and rerun affected checks.
- [ ] Update SESSION-03 checklist/evidence only for verified behavior; leave any remaining gaps unchecked.
- [ ] Inspect final diff/status and confirm no commit or other-worktree changes.

## Design sketch

Shape A: decorate each pending request with mutable write phase, then map only post-dispatch timeout/disconnect to `RpcOutcomeUnknownException`; leave `CancellationException` unchanged. The existing session owns this flag with the pending entry and writer, avoiding a second registry. Every new `connect` constructs a fresh session and therefore fresh IDs, capabilities, channels, and queues.

Shape B: introduce a retry/outcome policy to every API method and make call sites declare read-only/state-changing. Rejected because the low-level API has 36 schema methods, a caller-supplied classification is easy to omit, and this layer cannot prove retries safe. No retry exists; unknown is conservatively surfaced for any request whose write may have begun.

Pick Shape A: smallest internal state and conservative error behavior. A read-only call can also have an unknown RPC outcome, which is accurate and safe. Caller cancellation remains its original cancellation signal; KDoc must state that cancellation after write may leave Core outcome unknown.

## Current handoff

Verified units include the typed unknown-outcome mapping, caller-cancellation tests, response/write race handling, retryable transport close, reconnect feature/ID freshness, no replay after uncertain `file.write`, and the isolated Core dropped-response side-effect check. The focused tests, full `check`, and isolated Core run pass. Independent review found four remaining failures documented in `session-03-final-review.md`. Keep SESSION-03 unchecked until these are fixed, tested, and reviewed.
