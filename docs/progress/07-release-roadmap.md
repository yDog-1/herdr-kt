# Release roadmap for 0.x and 1.0

**Proposed policy.** Distribute 0.x as an early-access SDK without claiming full conformance. Release 1.0 only after the [existing final acceptance criteria](../spec/release.md#final-acceptance) pass and the public API is ready for a stability commitment. This plan does not approve an upload, replace the [release requirements](../spec/release.md), or change any [checklist result](07-release.md).

## Release milestones

| Milestone | What users get | What must be true |
| --- | --- | --- |
| `0.1.0-alpha.1` | A versioned preview for JVM and Android. Integrators can try the SDK against the pinned Core. | Verified artifacts and installation instructions, the preview safety checks below, and explicit approval of the namespace, registry, and upload. |
| `0.1.0`, then `0.x` | Usable early-access builds with release notes. The public API can still change. | Repeat the preview checks per release. Check the published dependency in downstream samples before dropping the `alpha` qualifier. Document breaking changes and migration steps. Use a new version for every change to published bytes. |
| `1.0.0-rc.1` | A candidate for a documented stable public API and support matrix. | Full acceptance passes for the candidate. Freeze the public API baseline, test a consumer's migration from the last 0.x release, and review outstanding upstream discrepancies. |
| `1.0.0` | A stable SDK with SemVer compatibility commitments. | Verify the actual final candidate against the same gates. Publish only after owner approval. The SDK version remains independent of Core's version. |

Use a [SemVer](https://semver.org/) prerelease for the first external build so dependency declarations and release notes show its preview status. In 0.x, reserve patch releases for compatible fixes as a project convention and put intentional compatibility breaks in a new minor release with migration notes. Do not support a Core version or environment just because the SDK compiles there.

## Order of work

`PREVIEW-1 → PREVIEW-2 → PREVIEW-3 → POST-1`. Build the release CI/CD pipeline only after the first manual 0.x publication. `CORE-1`, `STABLE-1`, and the individual `STABLE-2` verification batches can start independently if their files do not overlap. Serialize changes to shared ledgers and checklists. `STABLE-3` follows both stable workstreams and reuses the preview packaging checks and the release pipeline. Public promotion is an owner-approved action after candidate review, not a side effect of merging a PR.

### PREVIEW-1: Approve the distribution policy and Maven coordinates

- [ ] **Depends on:** Explicit owner approval of the preview policy and its impact, as required by the [scope policy](../spec/scope.md#what-complete-means). [BUILD-01](00-build.md) records approval for local or staging Maven repositories only, under `jp.ydog.herdr-kt:herdr-kt:0.1.0-SNAPSHOT`. A public upload is a separate decision.
- [ ] **Files:** `docs/spec/release.md` and the recorded policy decision, then `docs/progress/07-release.md` for verified progress. Record why a limited preview is useful and what it does not promise. Keep full acceptance intact and define a distinct preview tier before publishing under it.
- [ ] **Decision:** Prefer Maven Central for a public dependency that readers can resolve without package credentials. Verify control of a parent namespace such as `jp.ydog` before promising to keep `jp.ydog.herdr-kt`. If it cannot be verified, consider `io.github.ydog-1:herdr-kt` after verifying the namespace and obtaining owner approval. Set the external coordinates before the first publication and keep them through 1.0. The Kotlin package `jp.ydog.herdr.kt` need not change.
- [ ] **Fallback:** If Central setup is not ready, keep local or approved staging artifacts available for evaluation. Use GitHub Packages for a limited audience only if the owner approves and users can configure access tokens. It is not the same zero-credential installation experience as Maven Central.
- [ ] **Verification:** Review the exact registry, namespace, artifact IDs, access model, upload authority, and preview claims. Verify namespace ownership in the chosen registry. Do not expose credentials in docs, artifacts, test output, or PR jobs.

See [Central namespace verification](https://central.sonatype.org/register/namespace/), [Central publishing requirements](https://central.sonatype.org/publish/requirements/), and [GitHub's Maven registry authentication requirements](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-apache-maven-registry#authenticating-to-github-packages).

### PREVIEW-2: Build a candidate that an independent project can use

- [ ] **Depends on:** PREVIEW-1 for registry-specific setup. Local packaging work can start without registry credentials.
- [ ] **Files:** `build.gradle.kts`, `scripts/release/`, `README.md`, `docs/compatibility.md`, the changelog, and release workflow files as needed. Coordinate workflow and checklist ownership first.
- [ ] **Artifact set:** Build the Kotlin Multiplatform root, JVM, and Android publications at the same explicit, non-`SNAPSHOT` version. Check POMs, Gradle module metadata, transitive dependencies, source and documentation artifacts, licensing and NOTICE, and signatures or checksums required by the registry. Record the commit, Core archive identity, and artifact hashes. Build once per candidate and promote the verified bundle without rebuilding or replacing a published version.
- [ ] **Unit and build verification:** Reject missing variants, incorrect version or metadata, and a candidate that comes from unreviewed code or fails required CI. Validate the staged bundle with the selected registry's format checks without public release. For Central, use a [user-managed deployment](https://central.sonatype.org/publish/publish-portal-api/) after upload to staging is authorized. Keep promotion manual.
- [ ] **Live verification:** Resolve that bundle from a clean JVM and Android consumer, without a project dependency or `mavenLocal()` fallback. Use [`scripts/release/verify-maven.sh`](../../scripts/release/verify-maven.sh) as the starting point. Require the JVM sample to run and the Android consumer to resolve the AAR and run on the emulator. Drive `hello`, a typed RPC, and disconnect against pinned Core for the documented JVM local and Android SSH paths. Check a bounded failure and cleanup on each claimed path. The existing Android Maven consumer checks a codec, so it does not prove SSH from the installed artifact. Record emulator API level and tested host platforms rather than treating `minSdk` as a runtime test result.
- [ ] **Runtime budgets:** Keep the existing connection, cancellation, and cleanup deadlines. Record a trunk baseline for any new performance-sensitive code; do not add runtime code solely to publish a package.

### PREVIEW-3: Review the preview and approve the upload separately

- [ ] **Depends on:** PREVIEW-1 and PREVIEW-2. Use a named candidate from a reviewed commit. No pending correctness fix in a path that the preview promises may be assumed to work.
- [ ] **Files:** `README.md`, `docs/compatibility.md`, the changelog, and `docs/progress/07-release.md`. Record the reviewed version, CI run, Core pin, artifact hashes, tested environments, and known gaps.
- [ ] **Preview gate:** Pass the build, strict pinned-Core suite, SSH E2E, Android runtime, and independent consumer checks on the candidate. Require host-key verification, credential containment, cleanup, and applicable tests for data integrity. A failing, skipped, or absent required candidate check blocks publication. An unresolved defect involving credentials, wrong peer selection, or data loss blocks preview; document coverage gaps separately from observed defects.
- [ ] **Public claims:** State that the SDK is unofficial and that API stability and full conformance are not established. Name the validated Core version and environments. Identify limitations and any unverified feature instead of presenting the whole surface as supported. Keep full-conformance evidence visibly incomplete. Do not turn the stable gate green by skipping tests or changing report classifications.
- [ ] **Live verification and approval:** Review the release notes and bundle before the owner authorizes publication. After authorized upload, resolve the exact coordinates from the public registry in a fresh consumer and compare available artifacts to the verified bundle. On a defect, warn users and issue a new version; do not overwrite the old one.

### POST-1: Build the release CI/CD pipeline after the first 0.x publication

- [ ] **Depends on:** PREVIEW-3, including successful resolution from the public registry. Use the first manual publication to confirm which steps to automate. Do not require the new pipeline for `0.1.0-alpha.1`.
- [ ] **Files:** Release workflows under `.github/workflows/`, `scripts/release/`, and the release runbook. Keep existing PR and compatibility gates in place.
- [ ] **Pipeline:** Validate a release ref and its version. Run the appropriate preview or stable checks, build and sign the candidate once, and test the JVM and Android artifacts in clean consumers. Store the bundle, checksums, and test reports for review. Promote only that verified bundle after manual approval in a protected release environment. Keep publishing credentials out of PR jobs and the upstream detection workflow.
- [ ] **Verification:** Rehearse the pipeline in staging. A version mismatch, failing test, changed artifact hash, or missing approval must prevent public promotion. Check that the successful rehearsal preserves the candidate hashes from build through promotion and that an independent consumer can resolve the promoted artifacts.

### CORE-1: Check Herdr Core daily and notify maintainers

- [ ] **Depends on:** No package publication. Extend the existing [upstream detection workflow](../../.github/workflows/upstream-detection.yml) and detector under `scripts/upstream/` rather than creating a second scheduled scan.
- [ ] **Detection:** Replace the weekly schedule with a daily run at 06:17 UTC and keep manual dispatch. Check both the `herdrdev/herdr-core` default-branch HEAD and the latest stable tag. Compare against the Core pin in `upstream.lock` and distinguish changes on the default branch from a new stable release. Preserve the separate Herdr App check. Never update the pin or publish from this job.
- [ ] **Notification:** On a new difference, open a dedicated tracking issue or add a comment to its existing thread. Mention the configured maintainer so the job sends a notification rather than only editing the issue body. Include the pinned SHA, observed SHA or tag, comparison link, and workflow run. Remember the last notified state so the same difference does not notify again every day. No change produces no notification. A fetch or comparison failure fails the run and is reported separately, never as no change.
- [ ] **Verification:** Test no change, a new default-branch commit, a new stable tag, a repeated result, and acquisition failure. Use a controlled manual run to confirm the maintainer receives the notification. Give issue write permission only to the notification job for trusted scheduled or manual runs; PR checks remain read-only.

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
