# Initial independent review

Reviewer: `pstack:thermo-nuclear-review-subagent`, independent read-only review of the pre-repair implementation. The findings below were raised before the review fixes and are retained as the repair checklist.

## Findings and current repair status

- **Medium: interrupted writes could leave a damaged open stream.** Fixed by keeping the write lock through write failure cleanup, closing the session after any transport write failure or cancellation, and encoding before the write-failure boundary. Added partial-write failure coverage.
- **Medium: cancellation cleanup could retain pending slots.** Fixed by removing pending requests under `NonCancellable`. Timeout and caller-cancellation tests verify slot reuse.
- **Medium: receive cancellation could leave a zombie session.** Fixed by treating unexpected reader cancellation as terminal and completing pending waiters. Added a pending-call disconnect test.
- **Medium: public raw calls could switch Core wire state without switching the SDK.** Fixed by rejecting `hello`, `events.subscribe`, `terminal.attach`, and upload channel methods before sending. The SDK still does not implement event or stream APIs.
- **Medium: hello accepted unsupported generation and did not retain capabilities.** Fixed by validating generation 1 and strict boolean framed mode before switching, and exposing the full hello result on the connected session.
- **Medium: interop test could follow inherited XDG config to a live Core.** Fixed by using the existing exact-path isolation validator for executable, HOME, all XDG paths, Gradle home, session, and socket environment.
- **Low: malformed JSON-RPC fields could be coerced or routed.** Fixed by validating JSON-RPC version, IDs, method, params, result/error exclusivity, numeric error code, and string error message at the receive boundary.
- **Low: tests did not force out-of-order replies or reliably synchronize cancellation.** Fixed with reversed response order, duplicate reply, method-specific assertions, a separate cancellation barrier, and a bounded notification wait.
- **Low: public serialization types were exposed through an implementation-only dependency.** Fixed by declaring kotlinx serialization JSON as `api` in `commonMain`.

The first review found no issues in the valid hello read-ahead handoff, ordinary response routing, unknown and duplicate response handling, RPC error isolation, EOF cleanup, explicit close, or retry behavior. A fresh review is required after these fixes.
