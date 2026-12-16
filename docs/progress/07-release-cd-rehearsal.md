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
| Workflow lint and dependency verification | `actionlint` 1.7.12, `gh actions-lock --verify-local`, and authenticated `gh actions-lock --verify` passed. The regenerated lock covers all three workflows. |

## Hosted evidence still needed

After reviewed merge, follow the [rehearsal runbook](../central-preview.md#rehearse-on-github-actions-without-publishing). Record the dispatch SHA, run and attempt, runner image, all three CI results, JVM lifecycle and both packaged Android results, the original manifest hashes, and the workflow artifact ID and digest. Verify the downloaded bytes independently. Neither `ubuntu-22.04` KVM readiness nor artifact retention has been verified by a hosted run of this workflow.

Signing with a production key, Central validation and promotion, and public resolution are outside this slice. Do not use the disposable rehearsal version for any of them.
