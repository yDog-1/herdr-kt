# Release roadmap for 0.x and 1.0

`0.1.0-alpha.2` is available from Maven Central under the [limited early-access preview policy](../spec/release.md#approved-early-access-preview). See the publication records for [alpha.2](07-alpha2-publication.md) and [alpha.1](07-preview-publication.md). Release 1.0 only after the [final acceptance criteria](../spec/release.md#final-acceptance) pass and the public API is ready for a stability commitment. Preview publication does not change the [1.0 checklist](07-release.md).

## Release milestones

| Milestone | What users get | What must be true |
| --- | --- | --- |
| `0.1.0-alpha.1` | A versioned preview for JVM and Android. Integrators can try the SDK against the pinned Core. | Verified artifacts and installation instructions, the preview safety checks below, and explicit approval of the namespace, registry, and upload. |
| `0.1.0-alpha.2` | The published caller-resolved SSH API for JVM and Android. See [#191](https://github.com/yDog-1/herdr-kt/issues/191). | Public payloads and signatures match the signed candidate. Fresh consumers resolve both variants. The release workflow did not complete automated public verification. |
| `0.1.0`, then `0.x` | Usable early-access builds with release notes. The public API can still change. | Repeat the preview checks per release. Check the published dependency in downstream samples before dropping the `alpha` qualifier. Document breaking changes and migration steps. Use a new version for every change to published bytes. |
| `1.0.0-rc.1` | A candidate for a documented stable public API and support matrix. | Full acceptance passes for the candidate. Freeze the public API baseline, test a consumer's migration from the last 0.x release, and review outstanding upstream discrepancies. |
| `1.0.0` | A stable SDK with SemVer compatibility commitments. | Verify the actual final candidate against the same gates. Publish only after owner approval. The SDK version remains independent of Core's version. |

Use a [SemVer](https://semver.org/) prerelease for the first external build so dependency declarations and release notes show its preview status. In 0.x, reserve patch releases for compatible fixes as a project convention and put intentional compatibility breaks in a new minor release with migration notes. Do not support a Core version or environment just because the SDK compiles there.

## Order of work

`PREVIEW-1 → PREVIEW-2 → PREVIEW-3 → POST-1`. Build the release CI/CD pipeline only after the first manual 0.x publication. `CORE-1`, `STABLE-1`, and the individual `STABLE-2` verification batches can start independently if their files do not overlap. Serialize changes to shared ledgers and checklists. `STABLE-3` follows both stable workstreams and reuses the preview packaging checks and the release pipeline. Public promotion is an owner-approved action after candidate review, not a side effect of merging a PR.

### PREVIEW-1: Approve the distribution policy and Maven coordinates

- [ ] **Depends on:** The owner approved the limited preview policy and its impact. [BUILD-01](00-build.md) records earlier local or staging Maven coordinates. Production signing, staging upload for validation, and public promotion require separate owner authorization.
- [ ] **Files:** The [release requirements](../spec/release.md#approved-early-access-preview) record the policy and its limits. The [earlier candidate review](../preview-candidate-review.md) records the held bundle. It is not the published build.
- [ ] **Decision:** The owner selected Maven Central and retained `jp.ydog.herdr-kt`, with artifacts `herdr-kt`, `herdr-kt-jvm`, and `herdr-kt-android`. The owner reports that `jp.ydog` is Verified in Central Portal. Keep the coordinates through 1.0. The Kotlin package remains `jp.ydog.herdr.kt`.
- [ ] **Fallback:** If Central setup is not ready, keep local or approved staging artifacts available for evaluation. Use GitHub Packages for a limited audience only if the owner approves and users can configure access tokens. It is not the same zero-credential installation experience as Maven Central.
- [ ] **Verification:** Review the registry, namespace, artifact IDs, access model, upload authority, and preview claims before upload. An authorized operator must confirm the current Portal status before staging. Do not expose credentials in docs, artifacts, test output, or PR jobs.

See [Central namespace verification](https://central.sonatype.org/register/namespace/), [Central publishing requirements](https://central.sonatype.org/publish/requirements/), and [GitHub's Maven registry authentication requirements](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-apache-maven-registry#authenticating-to-github-packages).

### PREVIEW-2: Build a candidate that an independent project can use

- [ ] **Depends on:** PREVIEW-1 for registry-specific setup. Local packaging work can start without registry credentials. Do not sign or upload the [earlier held bundle](../preview-candidate-review.md). Build and test each new candidate before signing or upload.
- [ ] **Files:** `build.gradle.kts`, `scripts/release/`, `README.md`, `docs/compatibility.md`, the changelog, and release workflow files as needed. Coordinate workflow and checklist ownership first.
- [ ] **Artifact set:** Build the Kotlin Multiplatform root, JVM, and Android publications at the same explicit, non-`SNAPSHOT` version. Check POMs, Gradle module metadata, transitive dependencies, source and documentation artifacts, licensing and NOTICE, and signatures or checksums required by the registry. Record the commit, Core archive identity, and artifact hashes. Build once per candidate and promote the verified bundle without rebuilding or replacing a published version.
- [ ] **Unit and build verification:** Reject missing variants, incorrect version or metadata, and a candidate that comes from unreviewed code or fails required CI. After the owner authorizes staging upload for validation, upload the bundle and validate it with the selected registry's format checks without public release. For Central, use a [user-managed deployment](https://central.sonatype.org/publish/publish-portal-api/). The first manual preview kept promotion behind a separate owner decision. For subsequent `0.1.0` alphas, follow the [single-approval release runbook](../release-preview-runbook.md).
- [ ] **Live verification:** Resolve that bundle from a clean JVM and Android consumer, without a project dependency or `mavenLocal()` fallback. Use [`scripts/release/verify-maven.sh`](../../scripts/release/verify-maven.sh) as the starting point. Require the JVM sample to run and the Android consumer to resolve the AAR and run on the emulator. Drive `hello`, a typed RPC, and disconnect against pinned Core for the documented JVM local and Android SSH paths. Check a bounded failure and cleanup on each claimed path. See the [published preview compatibility results](../compatibility.md#published-preview) for the separate consumer and runtime checks. Record emulator API level and tested host platforms rather than treating `minSdk` as a runtime test result.
- [ ] **Runtime budgets:** Keep the existing connection, cancellation, and cleanup deadlines. Record a trunk baseline for any new performance-sensitive code; do not add runtime code solely to publish a package.

### PREVIEW-3: Review the preview and approve public promotion separately

- [ ] **Depends on:** PREVIEW-1 and PREVIEW-2. Use a named candidate from a reviewed commit. No pending correctness fix in a path that the preview promises may be assumed to work.
- [ ] **Files:** `README.md`, `docs/compatibility.md`, the changelog, and `docs/progress/07-release.md`. Record the reviewed version, CI run, Core pin, artifact hashes, tested environments, and known gaps.
- [ ] **Preview gate:** Pass the build, strict pinned-Core suite, SSH E2E, Android runtime, and independent consumer checks on the candidate. Require host-key verification, credential containment, cleanup, and applicable tests for data integrity. A failing, skipped, or absent required candidate check blocks publication. An unresolved defect involving credentials, wrong peer selection, or data loss blocks preview; document coverage gaps separately from observed defects.
- [ ] **Public claims:** State that the SDK is unofficial and that API stability and full conformance are not established. Name the validated Core version and environments. Identify limitations and any unverified feature instead of presenting the whole surface as supported. Keep full-conformance evidence visibly incomplete. Do not turn the stable gate green by skipping tests or changing report classifications.
- [ ] **Live verification and approval:** Review the release notes and bundle before the owner authorizes public promotion. After authorized public promotion, resolve the exact coordinates from the public registry in a fresh consumer and compare available artifacts to the verified bundle. On a defect, warn users and issue a new version; do not overwrite the old one.

### POST-1: Build the release CI/CD pipeline after the first 0.x publication

- [ ] **Depends on:** PREVIEW-3, including successful resolution from the public registry. Use the first manual publication to confirm which steps to automate. Do not require the new pipeline for `0.1.0-alpha.1`.
- [ ] **Files:** Release workflows under `.github/workflows/`, `scripts/release/`, and the release runbook. Keep existing PR and compatibility gates in place.
- [ ] **Pipeline:** Validate a release ref and its version. Run the appropriate preview or stable checks, build and sign the candidate once, and test the JVM and Android artifacts in clean consumers. Store the bundle, checksums, and test reports for review. For subsequent `0.1.0` alphas, one owner approval in a protected release environment authorizes signing, staging, and conditional promotion of that verified candidate. Promote only the deployment Central validates for that bundle. Keep publishing credentials out of PR jobs and the upstream detection workflow.
- [ ] **Verification:** Rehearse the pipeline in staging. A version mismatch, failing test, changed artifact hash, or missing approval must prevent public promotion. Check that the successful rehearsal preserves the candidate hashes from build through promotion and that an independent consumer can resolve the promoted artifacts.
- [ ] **Remaining verification:** For `0.1.0-alpha.2`, the [release run](https://github.com/yDog-1/herdr-kt/actions/runs/49923464629) passed CI and the packaged consumer checks, but failed during publication status polling. The workflow skipped `verify-public`. Independent checks [confirmed the published bytes and consumer resolution](07-alpha2-publication.md). [#200](https://github.com/yDog-1/herdr-kt/pull/200) fixed polling after that run. POST-1 stays open until a future authorized run completes publication and automated public verification without out-of-band recovery.

### CORE-1: Check Herdr Core daily and notify maintainers

- **Depends on:** No package publication. [PR #178](https://github.com/yDog-1/herdr-kt/pull/178) extended the existing [upstream detection workflow](../../.github/workflows/upstream-detection.yml) instead of adding a second scan.
- **Detection:** The workflow is scheduled daily at 06:17 UTC and permits manual dispatch. It checks the `herdrdev/herdr-core` default-branch HEAD and the latest stable tag against `upstream.lock` separately. It preserves the Herdr App check and does not change the pin or publish.
- **Notification:** The trusted default-branch job opens a tracking issue for a newly observed Core difference and mentions the repository owner. A [manual run](https://github.com/yDog-1/herdr-kt/actions/runs/49662958206) created [issue #179](https://github.com/yDog-1/herdr-kt/issues/179), and a [second run](https://github.com/yDog-1/herdr-kt/actions/runs/49663155892) did not duplicate it. Acquisition or comparison failures fail the run. PR fixture checks remain read-only.
- [ ] **Remaining verification:** Confirm a scheduled run on `main` and confirm that the maintainer receives the mention. Successful manual runs prove issue creation and deduplication, but not delivery to the maintainer's inbox.

### STABLE-1: Make candidate acceptance reports reproducible

- [ ] **Depends on:** No public preview. Resume [PR #28](https://github.com/yDog-1/herdr-kt/pull/28) with [issue #32](https://github.com/yDog-1/herdr-kt/issues/32) as the stable evidence backlog.
- [ ] **Files:** Release reporting scripts, reporting tests, CI definitions, and `docs/progress/06-conformance.md`. Keep the fix separate from any coverage promotion.
- [ ] **Verification:** Run the stock reporter on the correct pinned inventory and fresh result XML. Confirm it rejects a mismatched inventory, a missing mandatory test, and a missing required assertion. Record unresolved evidence as incomplete. An inventory digest mismatch is an input error, not a passing report. An ad hoc diagnostic is useful for triage but does not satisfy acceptance.

### STABLE-2: Close RPC, wire, official-test, and compatibility gaps

- [ ] **Depends on:** Individual SDK behavior tests can run independently of STABLE-1. Final acceptance depends on the corrected reporter. Keep each verification PR to one observable behavior or one dependency boundary.
- [ ] **Files:** [Typed RPC checklist](03-typed-rpc.md), [inventory checklist](00-inventory.md), contract tests, and the appropriate evidence ledger or compatibility record. Use one writer per shared file at a time.
- [ ] **First slice:** Review the local short-to-long terminal read change, then finish and verify the child-event filter case. Preserve existing rows and prove a missing witness is detected. Keep the cases partial unless the required assertions are all covered.
- [ ] **Remaining slices:** Cover typed parameters and results, required success and error cases, frames and capabilities, and applicable pinned Core and App assertions. Verify each supported runtime and transport. Keep upstream-only behavior outside the SDK claim and record exclusions individually. Use CORE-1 for upstream detection, then finish regeneration and regression verification as required by RELEASE-03. Reconcile RPC-01 through RPC-03, INVENTORY-01 and INVENTORY-02, and VERIFY-01 through VERIFY-03 against those results.
- [ ] **Verification:** Exercise the public API against the checksum-verified real binary. For flow control, deadlines, and cleanup, run the specified load and fault tests and compare against the applicable resource and time bounds. Require zero missing, skipped, or failed mandatory cases for stable acceptance. Resolve existing hosted failures, such as [PR #170](https://github.com/yDog-1/herdr-kt/pull/170), before counting those cases as passing.

### STABLE-3: Freeze the public API and qualify 1.0

- [ ] **Depends on:** STABLE-1 and STABLE-2, the packaging checks from PREVIEW-1 and PREVIEW-2, and the staged release pipeline rehearsal from POST-1.
- [ ] **Files:** Public API baseline, `docs/compatibility.md`, migration guide, changelog, candidate CI configuration, and `docs/progress/07-release.md`.
- [ ] **Verification:** Produce a `1.0.0-rc.N` from a reviewed commit. Compare the API and JVM binary compatibility surface, build a 0.x consumer against the candidate using the migration guide, and check the documented environments and transport behavior. Run every [final acceptance check](../spec/release.md#final-acceptance) on one candidate. Repeat the gates for the final `1.0.0` candidate with its exact artifacts and record separate decisions for acceptance and public upload.
