# Phase 1. Stream and local process transports

Read the [transport contract](../spec/transports.md) and [security rules](../spec/security.md).

- [ ] **LOCAL-01** Implement and test the arbitrary bidirectional stream contract, including short reads, partial writes, EOF, errors, cancellation, and close.
- [ ] **LOCAL-02** Implement the JVM local process transport. Test stderr draining, subprocess exit, startup output, and a missing executable.
- [ ] **LOCAL-03** Verify basic communication with the pinned Core through local `hc connect`. Record the tested OSes.
