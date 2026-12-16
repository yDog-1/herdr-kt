# Phase 5. Caller-resolved SSH open (#191)

This checklist covers the SDK transport entry point in `jp.ydog.herdr.kt.transport.ssh.resolved`.
The transport and security requirements are [S06 and S07](../spec/upstream.md#source-catalog):
Core `docs/machines.md` and `docs/security.md` at `d21484342a1431b018f41e753b328ad049983649`.
The resolved address and open budget policies are SDK behavior, not Core RPC methods. The Core pin,
`hc connect` command, and SDK artifacts remain unchanged.

- [x] **SSH-191-01** Open through caller-resolved addresses, keeping the configured host and port as the trust identity.
  - `ResolvedSshExecTest` passed `routesOnlyToSnapshotButTrustsConfiguredEndpoint`,
    `changedKeyIsRejectedForConfiguredHostAndPortBeforeAuthentication`, and `invalidCandidatesFailBeforeAcquiringCredentials`.
    The embedded server observed the default headless exec and completed a same-key rekey after handoff.
    A changed key stopped the connection before authentication. `ResolvedSshDialTest` verifies that only a TCP connect failure
    permits fallback and that cancellation or expiry prevents another socket allocation.
- [x] **SSH-191-02** Bound setup through transport delivery and release temporary credentials only after the worker finishes loading them.
  - `ResolvedSshExecTest` passed `deadlineClosesAnOpenedTransportBeforeItsCallerCanTakeOwnership`,
    `timeoutWhileLoadingDoesNotReleaseKeyFilesEarly`, `cancellationWhileLoadingDoesNotReleaseKeyFilesEarly`,
    `failedKeyLoadStillReleasesTheLease`, and `providerFailuresDoNotEscapeAsDiagnostics`.
    The handoff test failed before the fix because the SSH session stayed open past the deadline while delivery was queued.
  - `ResolvedSshExecTest.occupiedSlotRejectsBeforeAcquiringCredentialsAndIsReusableAfterCleanup` uses one injected slot
    to verify timeout, immediate overload rejection during credential acquisition and release, and reuse after settlement.
    The SDK uses four slots in production. `ResolvedSshReaderTest.slotIsReusableOnlyAfterUnhandedReaderExits` verifies that
    a failed open retains its slot until a tracked reader exits. Red and Green logs and JUnit reports are in `.audit/issue-191/`.
- [x] **SSH-191-03** Verify legacy SSH behavior, diagnostic containment, and the pinned Core SSH gate.
  - `SshExecTransportTest` (26 cases) and `SshCredentialLoggingTest.rejectedKeyPathStaysOutOfEnabledJschLogging` (#188) passed.
  - `./gradlew check ktlintCheck` passed with `HERDR_SSH_E2E_CORE` set to the checksum-verified Core v0.1.23 executable.
    `scripts/build-03/ssh_gate.py --verify-report` accepted all 9 required `SshExecCoreInteropTest` cases with no skips.
    The full JVM test task reported 419 cases: 364 passed, 55 skipped, and none failed. This was not a full pinned-Core conformance run.
- [ ] **SSH-191-04** Verify the resolved API in the packaged Android consumer. Assigned separately; not covered by the JVM fixtures.

Run the loopback fixtures and the #188 diagnostic regression from the repository root:

```sh
./gradlew jvmTest --tests '*ResolvedSsh*Test' --tests '*SshExecTransportTest' --tests '*SshCredentialLoggingTest'
```
