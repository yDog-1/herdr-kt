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
    The SDK uses four slots in production. `ResolvedSshReaderTest.slotIsReusableOnlyAfterUnhandedReaderExits` verifies
    that a failed open retains its slot until a tracked reader exits. The loopback tests also cover stopping before the
    next credential callback and closing an unclaimed transport when delivery fails without retrying the dispatch.
- [x] **SSH-191-03** Verify legacy SSH behavior, diagnostic containment, and the pinned Core SSH gate.
  - `SshExecTransportTest` (26 cases) and `SshCredentialLoggingTest.rejectedKeyPathStaysOutOfEnabledJschLogging` (#188) passed.
  - `./gradlew check ktlintCheck` passed with `HERDR_SSH_E2E_CORE` set to the checksum-verified Core v0.1.23 executable.
    `scripts/build-03/ssh_gate.py --verify-report` accepted all 9 required `SshExecCoreInteropTest` cases with no skips.
    The full JVM test task reported 365 passed, 55 skipped, and none failed. This was not a full pinned-Core conformance run.
- [x] **SSH-191-04** Verify the resolved API in the packaged Android consumer.
  - An external consumer selected the Android AAR from an unsigned local `0.1.0-alpha.2` bundle built at `6c6c4630`.
    On an API 36 x86-64 emulator, both codec controls passed. The consumer rejected a changed key for a configured host
    and port distinct from the dial address, then completed framed `hello` and `server.status` against pinned Core
    `0.1.23` using a generated credential lease. All 80 files matched the build manifest after the run.
  - In a disposable copy of Kelpi at [`aa0aace`](https://github.com/yDog-1/kelpi/tree/aa0aacefd698125d953dbf0a6cc5808e6b6ede99),
    the migrated debug app compiled and seven targeted host-side tests passed against the same AAR without the SDK patch.
    This does not establish Kelpi device behavior, Android support beyond the tested emulator, or a Maven Central release.

- [x] **SSH-208-01** Clear loaded key identities on the resolved setup worker before exec or on setup failure.
  - `ResolvedSshIdentityTest` covers successful authentication, rekey and exec output, rejected authentication,
    partial key load, lease release failure, timeout, and cancellation. All six tests observed one retained identity before
    the fix and none after it. The timeout and cancellation tests wait for the setup worker to release its slot.
  - The public `0.1.0` Android AAR retained one identity after authentication in a JVM loopback probe. A locally built
    Android AAR passed the same probe with no identities before or after closing the transport. Both AARs released the
    credential lease and received the expected exec output. This check does not establish runtime behavior on Android.

Run the loopback fixtures and the #188 diagnostic regression from the repository root:

```sh
./gradlew jvmTest --tests '*ResolvedSsh*Test' --tests '*SshExecTransportTest' --tests '*SshCredentialLoggingTest'
```

For the packaged check, [build a local Android-enabled bundle](../../scripts/release/consumer/README.md#local-preview-bundle)
and consume that same bundle with `ANDROID_RELEASE_DEVICE=true` in the Android development shell. Use an isolated
emulator environment and no personal Android Debug Bridge credentials.
