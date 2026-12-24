# Android SSH CI and release rehearsal

Issue [#220](https://github.com/yDog-1/herdr-kt/issues/220) tracks the gap between host SSH tests and the packaged Android release gate. The [release runbook](../release-preview-runbook.md#verify-android-ssh-before-tagging) describes the checks and the pre-tag procedure.

## Observed release failure

- [Release run 51492338605](https://github.com/yDog-1/herdr-kt/actions/runs/51492338605/job/159133180596) failed before signing or upload. The packaged Android consumer reported `ENETUNREACH` when connecting from the emulator to `10.0.2.2`.
- [Fresh run 51494156131](https://github.com/yDog-1/herdr-kt/actions/runs/51494156131/job/159138721790) for the same tag and commit passed the packaged Android SSH check. The retry does not establish the cause of the first runner's missing route.
- Before the tag, the `build`, `jvm-core`, and `ssh-e2e` checks and local Android compilation and host tests passed. None established the hosted emulator-to-host packaged SSH path. See the issue for the incident context.

The source and packaged fixtures verify framed `server.status` against Core `0.1.23`, pinned at `d21484342a1431b018f41e753b328ad049983649` in [`upstream.lock`](../../upstream.lock). The protocol operation corresponds to `crates/herdr-core/tests/m0.rs`. This issue changes the test and release path, not the SDK contract.

## Acceptance evidence

- [ ] Run hosted `android-ssh` source SDK instrumentation on a PR, a `main` push, and a reusable CI call. Record the commit, run URLs, and results, including the real OpenSSH and `server.status` assertions.
- [ ] Dispatch **Release candidate rehearsal** from protected `main` with the intended version and exact SHA. Record the run and attempt, the successful called CI and candidate jobs, Android probe results, artifact ID and digest, record SHA-256, and independent artifact verification. Confirm the remote `main` tip still matches before tagging. The workflow must reject a mismatched expected SHA and checkout HEAD.
- [ ] Verify bounded emulator and guest-to-host readiness and useful diagnostics for route or TCP, host-key, authentication, and SDK or Core failures. Record the commands and actual results without credentials. Do not weaken the existing packaged release gate.
- [ ] Observe the new check for stability before proposing a required-check rollout. Obtain explicit owner authorization before any repository settings change. No required-check change is established by this checklist.

A local emulator pass, a host JVM pass, or a successful retry is not a substitute for a successful hosted packaged rehearsal on the intended release SHA. Leave the hosted items unchecked until their evidence exists.
