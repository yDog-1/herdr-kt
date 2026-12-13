# SESSION-03 fix sketch

## Required observable contract

- The call's timeout starts when the public call starts. An expired request must not start a transport write. A request that began a write but lacks a correlated response has unknown outcome and must not be retried.
- Caller cancellation takes precedence over any concurrently routed response or transport failure. A transport-local cancellation is not caller cancellation; a correlated Core response can still establish the result/error.
- Failed handshake remains the primary `connect` error. Cleanup failures are suppressed, not substituted.
- The integration fixture must publish the request ID before the delegate can expose the corresponding response, with synchronization for cross-coroutine visibility.

## Competing shapes

1. Extend `callInternal`'s loose boolean with start/deadline values, then add conditions in writer and response paths. This is smaller locally but repeats deadline/caller state interpretation across call and write layers.
2. Model per-call outcome as an owned state (`deadlineNanos`, write-started, caller cancellation), with monotonic expiration checked at the final write boundary; let the caller job decide cancellation precedence, while normal transport failure/reply arbitration stays scoped to the call. At connect boundary retain handshake throwable and append close failures as suppressed. In fixture, capture outgoing complete request before delegate write, then use one synchronized target ID shared by response reader.

## Choice

Choose shape 2's ownership boundaries but avoid a larger new abstraction: use a single monotonic deadline primitive passed into existing internal call/writer methods; check immediately before write, keep caller-job cancellation distinct from transport `CancellationException`, and ensure active before accepting an already-completed reply. Connect owns cleanup suppression. Fixture owns synchronized request parsing/publication before forwarding. No automatic resend and no user-visible outcome guarantee beyond existing `RpcOutcomeUnknownException`.

## Acceptance / next implementation

Create deterministic failing tests first for each behavior, then make the minimal code changes in `HerdrSession` and `HerdrSessionCoreInteropTest`. The only caller/transport boundary change is internal. No public API signature changes. Do not mark SESSION-03 or commit until tests, full checks, isolated Core, independent correctness review, and no-comments review all complete.

## Resumed correctness review changes

### New acceptance cases

- A failed handshake remains primary if caller cancellation arrives while its successful transport shutdown is waiting for the reader.
- A cleanup `Error` during an established-session write failure must not disappear when the correlated reply lets the RPC result recover. Failed-connect rollback is different: the handshake remains primary and the cleanup throwable is attached as suppressed.
- Caller cancellation observed while synchronous request serialization fails must remain the caller-visible cancellation.

### Competing shapes

1. Add local guards around `reader.join`, reply recovery, and JSON serialization, and preserve the shared cleanup helper. This duplicates exception policy at call sites and keeps its boolean result ambiguous.
2. Let each cleanup boundary own its failure policy: failed connect performs transport shutdown and reader join under `NonCancellable`, retaining the handshake failure and suppressing any cleanup throwable; established-session termination suppresses ordinary cleanup exceptions onto the session failure but propagates cleanup `Error`s. In `callInternal`, capture ordinary exceptions through cleanup and check caller cancellation before returning any result.

Choose shape 2. It separates rollback (primary connect failure is preserved regardless of cleanup throwable) from established-session shutdown (an `Error` is not silently swallowed), and puts cancellation precedence at the RPC boundary. Keep the existing monotonic deadline, request state, and fixture synchronization unchanged.

### Acceptance

Tests must fail before production edits for the three cases above. Keep no public signature changes, no retries, and no commits.

## Final review follow-up

The post-fix review found three more lifecycle failures. A cleanup `Error` can mask caller cancellation, `connect()` can return after a timely hello reply even though the writer closed the transport, and a concurrent close retry can snapshot suppressed failures before the reader records its first close error.

Two shapes for close failures:

1. Keep relying on `terminalCause.suppressed` and copy that list during connect rollback. This keeps the current data model, but the writer and reader can update different failures after the snapshot.
2. Store every transport-close failure in a list owned by `transportCloseLock`. Record before releasing the lock. Connect rollback reads that list under the same lock and adds each throwable to the primary connect failure once.

Choose shape 2. The close lock already serializes retries, so it should own both close completion and failure history. At the call boundary, capture any `Throwable`, remove the pending request, then let caller cancellation win before returning a result or rethrowing a failure. Preserve the captured failure as suppressed on cancellation. At connect, require the session to remain open after hello and before returning it. When cleanup throws during handshake, select the recorded handshake failure as primary and attach cleanup failures.

Tests must first prove caller cancellation wins over cleanup `Error`, failed connect preserves a write failure when cleanup throws `Error`, and `connect()` rejects a transport closed after hello response. Extend the close-failure race test to assert every close attempt remains attached to the primary failure. Keep SESSION-03 open until the independent reviewer accepts the final implementation.
