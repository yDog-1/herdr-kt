# Phase 2. Session and handshake

Read the [wire protocol](../spec/protocol.md) and [official test policy](../spec/testing.md#official-test-inventory).

- [ ] **SESSION-01** Verify plain RPC, request ID matching, results, errors, notifications, and concurrent response routing.
- [ ] **SESSION-02** Verify `hello`, capabilities, and the framed switch without losing buffered bytes. Port the applicable upstream basic communication tests and verify discovery against the pinned Core.
- [ ] **SESSION-03** Verify timeouts, late or duplicate responses, cancellation, disconnect, and resource cleanup. Check that reconnect uses a fresh session and does not retry uncertain changes.
