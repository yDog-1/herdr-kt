# Phase 5. SSH

Read the [transport requirements](../spec/transports.md) and [security rules](../spec/security.md).

- [ ] **SSH-01** Implement the SSH exec transport. Verify headless operation, authentication, host key verification, and separation of protocol data from stderr.
- [ ] **SSH-02** Pass E2E tests through a dedicated SSH server to the pinned Core. Verify key authentication, unknown and changed host keys, cancellation, and disconnection.
