# Android SSH CI and release rehearsal

Issue [#220](https://github.com/yDog-1/herdr-kt/issues/220) tracks the gap between host SSH tests and the packaged Android release gate. The [release runbook](../release-preview-runbook.md#verify-android-ssh-before-tagging) describes the checks and the pre-tag procedure.

## Observed release failure

- [Release run 51492338605](https://github.com/yDog-1/herdr-kt/actions/runs/51492338605/job/159133180596) failed before signing or upload. The packaged Android consumer reported `ENETUNREACH` when connecting from the emulator to `10.0.2.2`.
- [Fresh run 51494156131](https://github.com/yDog-1/herdr-kt/actions/runs/51494156131/job/159138721790) for the same tag and commit passed the packaged Android SSH check. The retry does not establish the cause of the first runner's missing route.
- Before the tag, the `build`, `jvm-core`, and `ssh-e2e` checks and local Android compilation and host tests passed. None established the hosted emulator-to-host packaged SSH path. See the issue for the incident context.

The source and packaged fixtures verify framed `server.status` against Core `0.1.23`, pinned at `d21484342a1431b018f41e753b328ad049983649` in [`upstream.lock`](../../upstream.lock). The protocol operation corresponds to `crates/herdr-core/tests/m0.rs`. This issue changes the test and release path, not the SDK contract.

## Acceptance evidence

- [x] Run hosted source SDK instrumentation on a PR, a direct `main` push, and a reusable CI call.
- [x] Verify the protected-`main` unsigned packaged rehearsal for the exact `v0.4.0` release SHA, including the retained artifact. Reject mismatched expected SHA and checkout HEAD.
- [x] Verify readiness and distinguish route/TCP, host-key, authentication, and SDK/Core failures using hosted and isolated controls.
- [ ] Observe `android-ssh` for stability before proposing a required-check rollout.

### Hosted source SDK check

| Trigger | Exact head and checkout | Run / attempt and Android job |
| --- | --- | --- |
| PR [#221](https://github.com/yDog-1/herdr-kt/pull/221) | PR head `31a0be3281c2ca2a90121a96a01176cdd9844292`; tested `refs/pull/221/merge` at `d1f1ae8bbdbcb3dcb53e928b2031c3495f41e194` | [51527245008 / 1 — `android-ssh`](https://github.com/yDog-1/herdr-kt/actions/runs/51527245008/job/159244823697) |
| Direct `push` to `main` | `16bb36a83a1ab57fbc242a248b9f46b5d455d2c6` | [51789065115 / 1 — `android-ssh`](https://github.com/yDog-1/herdr-kt/actions/runs/51789065115/job/160105911540) |
| Rehearsal calling `ci.yml` on protected `main` | `16bb36a83a1ab57fbc242a248b9f46b5d455d2c6` | [51789257500 / 1 — `ci / android-ssh`](https://github.com/yDog-1/herdr-kt/actions/runs/51789257500/job/160106609525) |

All three passed on hosted API 36 x86-64. Each reported `host SSH fixture listening (127.0.0.1)`, `guest TCP fixture reachable (10.0.2.2)`, and `ANDROID_SSH_CORE_PASS` with instrumentation code `-1` (success). The marker requires the source SDK to authenticate with real OpenSSH, open a framed Core session, and assert `server.status` version `0.1.23`. Both runs at the release SHA also reported `ANDROID_SSH_HOST_KEY_PROBE_PASS`. These jobs do not test Maven packaging. The direct `main` job is separate from both the PR merge-ref job and the reusable invocation.

### Unsigned `v0.4.0` rehearsal and release cross-check

[Rehearsal 51789257500, attempt 1](https://github.com/yDog-1/herdr-kt/actions/runs/51789257500) dispatched version `0.4.0` on protected `main` with expected SHA, event SHA, and checkout HEAD all `16bb36a83a1ab57fbc242a248b9f46b5d455d2c6`. The [dispatch gate](https://github.com/yDog-1/herdr-kt/actions/runs/51789257500/job/160106538750), all four called CI jobs, and the [candidate job](https://github.com/yDog-1/herdr-kt/actions/runs/51789257500/job/160108561818) passed. The workflow rejects an input/event SHA mismatch at the gate and an event/checkout mismatch before building. The [tag-trigger validation](https://github.com/yDog-1/herdr-kt/actions/runs/51791062701/job/160112295906) later confirmed that the annotated `v0.4.0` tag peeled to the then-current remote `main` tip. This is historical evidence, not confirmation of a manual pre-tag check or authorization for a new tag.

The candidate job verified KVM, ran a live JVM consumer, and ran the packaged Android codec positive and negative controls. The Android consumer resolves the retained Maven bundle in a separate Gradle build, not from the SDK sources. It reported the same host-listener and guest-TCP readiness labels above, `MAVEN_ANDROID_SSH_HOST_KEY_REJECTED` for the deliberate key mismatch, and `MAVEN_ANDROID_SSH_CORE_PASS` for authenticated OpenSSH, framed `hello`, and `server.status` with Core `0.1.23`. Both expected SSH outcomes returned instrumentation code `-1`. The separate [release candidate job, 51791078703 / 1](https://github.com/yDog-1/herdr-kt/actions/runs/51791078703/job/160114075712) reran those packaged checks on the same SHA and passed; it did not use the rehearsal bundle as its release candidate.

| Independently verified rehearsal evidence | Value |
| --- | --- |
| [Unsigned artifact](https://github.com/yDog-1/herdr-kt/actions/runs/51789257500/artifacts/17850458627) | `17850458627` (`unsigned-candidate-51789257500-1`) |
| Artifact ZIP SHA-256 (GitHub artifact metadata) | `761f43a8221b24b3901d4c34b16ab0554b4c105395dd14508b7a46b236e4ee6d` |
| `rehearsal.json` SHA-256 (candidate job's original record checksum) | `523d79162c84c634dd2b2e3ecd103ad2591259a873a3dfe25b215e17cd1912cc` |
| Verified bundle manifest SHA-256 | `1deb1c8ac5d0e7f6f0a5b939d52790b1f228331f3180b72987ae06ed25ea3da9` |

The downloaded ZIP and extracted record matched the checksums from GitHub metadata and the candidate job, respectively. From the exact release source tree, the [documented independent verification](../central-preview.md#rehearse-on-github-actions-without-publishing) (`sha256sum --check --strict` and `rehearsal-manifest.py verify`) passed for `0.4.0`, repository `yDog-1/herdr-kt`, `refs/heads/main`, run `51789257500`, attempt `1`, job `candidate`: it matched the run identity and Core pin and verified the retained payload against the manifest. This review did not tag, sign, or publish anything.

### Failure classification

| Failure stage | Evidence |
| --- | --- |
| Emulator readiness / route / TCP, before SSH | The hosted jobs passed the boot check (180-second boot deadline) and `android-ssh-readiness.py` host and guest probes (5- and 15-second budgets, plus a bounded route lookup on guest failure). The guest probe must reject a closed loopback port before accepting a connection to the listener. `python3 scripts/test_android_ssh_readiness.py -v` passed all six isolated tests: missing listener, `connection refused`, and hung ADB fail boundedly; `network unreachable` is distinct from `route lookup not permitted`; the tests also check sanitization and reject an always-successful probe. The route and ADB errors here were simulated, not induced on a hosted emulator. |
| Host-key verification | The three source jobs ran `scripts/android-device-e2e.sh` with `HERDR_ANDROID_SSH_FAILURE_CONTROLS=true`: the wrong pinned key produced `SSH_HOST_KEY_REJECTED`. Both packaged jobs independently confirmed `MAVEN_ANDROID_SSH_HOST_KEY_REJECTED`. |
| Authentication | In the same hosted source controls, the correct host key with an unauthorized client key produced `SSH_AUTHENTICATION_FAILED`. |
| SDK/Core, after authentication | In the hosted source controls, authenticated `server.status` succeeded and then `terminal.get` on a nonexistent terminal returned Core error `-32000` on the same framed session. The job required that code and `SSH_OTHER_FAILURE`. The separate invalid-port control also returned `SSH_OTHER_FAILURE`, but does not prove the Core path. The packaged jobs did not enable these authentication and Core negative controls. |

No hosted route outage or emulator boot timeout was deliberately reproduced. The isolated readiness results do not diagnose the original `v0.3.0` route failure.

### Required-check rollout

The active [`main` ruleset 29688388](https://github.com/yDog-1/herdr-kt/rules/29688388) requires `build`, `jvm-core`, and `ssh-e2e` only. `android-ssh` runs on PRs but is not branch-required. Additional successful PR and direct `main` jobs support feasibility (for example, [PR Android job](https://github.com/yDog-1/herdr-kt/actions/runs/51788037623/job/160102650808) and [main Android job](https://github.com/yDog-1/herdr-kt/actions/runs/51758281690/job/160007170361)), but this sample does not establish the frequency of runner, KVM, or emulator-network failures. Keep it informational and continue observing before a separate, explicitly owner-authorized settings decision. No settings changed.
