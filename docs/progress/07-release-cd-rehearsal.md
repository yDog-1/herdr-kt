# POST-1 evidence: unsigned candidate rehearsal

This is the second slice of [POST-1](07-release-roadmap.md#post-1-build-the-release-cicd-pipeline-after-the-first-0x-publication). It builds and verifies an unsigned candidate. It does not complete POST-1 or satisfy the 1.0 release checks.

- Base: `112c78c9ebf6c2525ecf8fcb7861a349176e29d6` ([#194](https://github.com/yDog-1/herdr-kt/pull/194)), which added explicit-version offline preflight.
- Core: `v0.1.23` at `d21484342a1431b018f41e753b328ad049983649`. Both runtime fixtures verify the Linux x86-64 archive SHA-256 `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`. The JVM sample exercises the framed connection and terminal path against real Core. The Android APK uses the retained AAR for codecs and strict SSH, including rejection of a wrong host key and a live `server.status` on Core. See the [packaged Android fixture](../../scripts/android-device-e2e.sh) and [SSH change tracked in #191](https://github.com/yDog-1/herdr-kt/issues/191).
- Workflow: [release-candidate.yml](../../.github/workflows/release-candidate.yml) calls the unchanged checks in `ci.yml` at the dispatch SHA. The candidate job records and rechecks the hashes of the retained repository. The job uploads only the verified unsigned files and rehearsal record to Actions.

## Local evidence

| Check | Evidence |
| --- | --- |
| Version and file identity | `python3 -m unittest discover -s scripts/release/tests -p test_rehearsal_manifest.py`. Red: the rehearsal command did not exist. Green: accepted a disposable prerelease and rejected stable, `SNAPSHOT`, unsafe input, a changed attempt, a modified AAR, and a modified AAR with a regenerated bundle manifest. |
| Live Maven consumer wiring | `bash scripts/release/tests/bundle.sh`. Red: the fake lifecycle was never called by `consume-live`. Green: the lifecycle received the classpath for the standalone usage sample. The bundle test also checks changed, missing, and extra Maven files. |
| Archive notices | `python3 scripts/release/tests/publication-metadata.py <candidate>/repository`. Before the change, this check accepted a copy of the preview AAR with its `NOTICE` removed. It now rejects that copy and accepts the unmodified preview repository. |
| Workflow lint and dependency verification | `actionlint` 1.7.12, ShellCheck 0.11.0, `gh actions-lock --verify-local`, and authenticated `gh actions-lock --verify` passed. The regenerated lock covers all three workflows. |
| Dispatch guard | Local invocations with a different checkout SHA or `GITHUB_REF_PROTECTED=false` refused to create an output directory. |
| Existing release tests | The 18 Python tests in `scripts/release/tests` passed, including the existing Central-bundle tests with a disposable key. The workflow itself does not sign. |

### Local retained candidate

A replay at implementation commit `c0bbefe818d590638563c9f3120ea03760a5d99d` used `0.0.0-alpha.0` and a synthetic dispatch identity. The pinned Nix Android shell ran on local Linux x86-64 with KVM. The replay used a disposable Gradle home and a read-only dependency cache. It downloaded the Gradle distribution and checksum-verified Core archive. There was no Actions upload or Portal call.

- One publication build produced the retained repository. Preflight accepted 16 unsigned components. The publication check verified notices, metadata, and static API documentation in all three publications.
- The JVM consumer received live terminal input and output from Core, handled a rejected RPC, and disconnected. The lifecycle fixture confirmed exit of the observed Core server PID. A first attempt had failed because the Nix shell's nested `TMPDIR` made the Unix socket path too long. The successful replay used `/tmp` for the lifecycle fixture without relaxing its isolation or deadlines.
- The packaged Android codec controls passed. The packaged SSH probe reported `MAVEN_ANDROID_SSH_HOST_KEY_REJECTED` and `MAVEN_ANDROID_SSH_CORE_PASS` from the same consumer APK.
- The bundle manifest SHA-256 was `0ccc04e7eebd14eef9cd731ce4689b8547740a5993838a5dada2c8d31cf4ff26` before and after the consumers. The rehearsal record SHA-256 was `210db4d245a451c957dc2601bedc042a58339acf58b7a1dac075f149cd418e6d`. Verification of a separate local copy passed against the original logged checksum and expected dispatch fields. This was not a GitHub artifact transfer.

### Local shared CI checks

The first local schema-check invocation exited 1 because the wrapper misquoted the `awk` command. A separate rerun executed the four lines from the CI schema step verbatim with `bash -e` at clean commit `4752e6fa7caca25a1686f1a317ae335724d94a67`. It exited 0 and matched schema SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`. The local rerun log is `.audit/schema-check-rerun.log`.

`./gradlew --offline --no-daemon check`, inventory tests, isolated lifecycle tests, report gate tests, and standalone pinned-Core SSH E2E passed. The full `jvmCoreTest` report did not pass locally: 2 of 243 tests failed in the unchanged `PinnedCoreTerminalKillOutcomesTest`. The routed kill and local save failure assertions observed signal 15 where the tests expected signal 1. `jvm_core_gate.py` rejected the report. The cause of the signal difference is unconfirmed. [Hosted CI run 49780917354](https://github.com/yDog-1/herdr-kt/actions/runs/49780917354) passed all three jobs on `main` at the base SHA only. That run does not establish a pass for the candidate CI dependency. No shared checks changed.

## Hosted evidence still needed

A read-only GitHub API check at `112c78c9ebf6c2525ecf8fcb7861a349176e29d6` reported `main` as `protected: false`. The branch rules endpoint returned no active rules. The workflow will refuse to build from that unprotected ref. The repository owner must review and configure protection separately. This slice did not change repository settings.

After reviewed merge and branch protection, follow the [rehearsal runbook](../central-preview.md#rehearse-on-github-actions-without-publishing). Record the dispatch SHA, run and attempt, runner image, all three CI results, JVM lifecycle and both packaged Android results, the original manifest hashes, and the workflow artifact ID and digest. Verify the downloaded bytes independently. Neither `ubuntu-22.04` KVM readiness nor artifact retention has been verified by a hosted run of this workflow.

Signing with a production key, Central validation and promotion, and public resolution are outside this slice. Do not use the disposable rehearsal version for any of them.
