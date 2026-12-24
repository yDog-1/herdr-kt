# Publish a 0.x SDK release

Use **Publish SDK release** (`.github/workflows/release.yml`) to publish an approved, unpublished 0.x version. A new qualifying tag push starts it on protected `main`. The separate `central-promotion` approval is still required before publication. Merging a PR does not start a release. The workflow does not publish prerelease versions or accept a stable release.

The [early-access policy](spec/release.md#approved-early-access-preview) limits claims to the tested Linux x86-64 JVM local-process and Android API 36 x86-64 emulator SSH paths against Core `0.1.23`. A suffix-free 0.x version is still unofficial and unstable. It does not establish full conformance or satisfy the [1.0 acceptance criteria](spec/release.md#final-acceptance).

The [published alpha previews](progress/07-release-roadmap.md#release-milestones) remain available under their original versions. Do not republish them. The [unsigned rehearsal](../.github/workflows/release-candidate.yml) remains separate and still accepts prerelease versions. [Run 49785789339](https://github.com/yDog-1/herdr-kt/actions/runs/49785789339) was an unsigned `0.0.0-alpha.0` rehearsal, not a release candidate to sign or upload.

## Check the protected release environment

Use the existing `central-promotion` GitHub Actions environment in `yDog-1/herdr-kt`. Confirm that it allows only the exact `main` branch and no tags, lists `yDog-1` as the sole required reviewer, and disallows administrator bypass. If the owner dispatches, leave **Prevent self-review** off so the owner can approve the job. If an authorized operator dispatches instead, enable **Prevent self-review**. Dispatch does not count as approval. Stop if any required protection is missing. The YAML reference does not configure these rules.

Keep `RELEASE_INTEGRATION=central-promotion`. Before the tag push or manual dispatch, the owner or authorized operator configures these values in the same environment:

| Setting | Value |
| --- | --- |
| Secret `CENTRAL_TOKEN_BASE64` | Copy the **Username : Password (base64)** value directly from the [Portal User Token page](https://central.sonatype.com/usertoken) for a dedicated, expiring token authorized for `jp.ydog`. Paste only that value, without a `Bearer` prefix, quotes, or spaces. Do not encode it again. Base64 is not encryption; protect this value like the password. |
| Variable `RELEASE_GPG_FINGERPRINT` | Verified full 40-hex-digit public primary fingerprint. |
| Secret `RELEASE_GPG_PRIVATE_KEY` | Dedicated armored private signing key, not the one-release key from `0.1.0-alpha.1`. |
| Secret `RELEASE_GPG_PASSPHRASE` | Single-line passphrase for that key, at most 400 bytes. |

The workflow no longer uses `release-signing` or `central-staging`. Do not set release variables or secrets at the repository or organization level. Never put credentials in dispatch inputs, workflow files, logs, or artifacts. Only the signer step receives the signing secrets. Only the Central upload, status, and promotion steps receive the Portal token. `USER_MANAGED` defers publication without limiting what the token can do. Verify the namespace status and the release public key's availability to Central before the tag push or manual dispatch.

## Verify Android SSH before tagging

The following checks cover different paths. A host test or a source SDK emulator test cannot replace the packaged release rehearsal.

| Check | Environment and coverage |
| --- | --- |
| `testAndroidHostTest` | Host JVM tests for Android-targeted code. No emulator or guest-to-host SSH path. |
| CI `ssh-e2e` | JVM on the Linux host against a dedicated OpenSSH server and pinned Core. It does not test emulator networking. |
| Local emulator | `nix develop .#android -c bash scripts/android-device-e2e.sh` runs the same source SDK SSH check on a local emulator. It does not establish hosted runner behavior. |
| CI `android-ssh` | Hosted emulator instrumentation exercises the source SDK against real OpenSSH and Core. The failure controls include a successful `server.status` followed by a rejected `terminal.get` on the same authenticated session. It does not test the published package. |
| **Release candidate rehearsal** | Explicit dispatch on protected `main` builds an unsigned candidate and tests its packaged Android consumer on a hosted emulator. It does not sign or publish. |

Before approving a tag, run the packaged rehearsal for the intended release version and exact current `main` SHA. It does not run automatically on every `main` push.

1. Fetch `main`, record its full SHA as `release_sha`, and set `version` to the intended suffix-free release version. Verify the remote tip with `git ls-remote origin refs/heads/main`. If `origin` is not `yDog-1/herdr-kt`, use the canonical repository URL instead.
2. Dispatch the protected `main` workflow. The workflow rejects a dispatch SHA or checkout HEAD that differs from `expected_sha`.

   ```sh
   gh workflow run release-candidate.yml -R github.com/yDog-1/herdr-kt --ref main \
     -f version="${version:?Set the intended version}" \
     -f expected_sha="${release_sha:?Set the full main SHA}"
   ```

3. In **Actions → Release candidate rehearsal**, identify the run and attempt. Confirm the ref, dispatch SHA, version, and expected SHA match the intended release. Confirm the dispatch gate, called CI workflow, and candidate job all succeed, with no skipped required jobs or tests. Inspect the candidate job for the KVM check, packaged codec controls, `MAVEN_ANDROID_SSH_HOST_KEY_REJECTED`, and `MAVEN_ANDROID_SSH_CORE_PASS`. A failed, cancelled, or skipped run is not a pass.
4. Record the run ID and attempt. Get the artifact ID and digest from the upload step. Get the record SHA-256 from the candidate job summary. Download that attempt's unsigned artifact. From a checkout at `release_sha`, verify the record checksum and the retained candidate using the commands in [the artifact verification procedure](central-preview.md#rehearse-on-github-actions-without-publishing). Set its `dispatch_sha` to `release_sha` and `version` to the intended release version. Use the original job summary as the independent checksum source, not the downloaded record.
5. Immediately before tagging, check the canonical remote `main` SHA again. If it differs from `release_sha`, stop and rehearse the new intended commit. Do not move a tag to repair a mismatch. The release workflow still runs its own packaged Android gate; the rehearsal does not replace it or authorize publication.

### Diagnose Android SSH failures

Use the failing step, readiness status, and available instrumentation errors to investigate these cases. The probe reports host listener, guest TCP, and route lookup status. It uses fixed labels such as `connection refused`, `network unreachable`, or `route lookup not permitted`. It does not print raw routes or command output. A denied route lookup alone does not show that the guest cannot connect. Keep logs free of private keys, credentials, and authentication material.

- **Emulator or route readiness:** KVM, boot, guest route, or guest-to-host TCP connection fails before SSH. Inspect the runner image, emulator readiness, route, and connection diagnostics. An `ENETUNREACH` failure is not evidence of an SSH authentication failure.
- **Host key:** TCP connects, but host-key verification rejects the expected fixture key. Check the fixture's public host key and endpoint. The deliberate wrong-key rejection is a required positive control, not a failure to suppress.
- **Authentication:** `SSH_AUTHENTICATION_FAILED` means SSH reached the authentication step but did not authenticate. Check the fixture setup without exposing keys.
- **Other SSH, SDK, or Core failure:** `SSH_OTHER_FAILURE` covers failures outside host-key verification and authentication, such as an instrumentation error, an SSH disconnect, or a failed Core RPC. Check the preceding readiness and instrumentation results. Do not disable host-key checks, authentication, readiness deadlines, or the SDK assertion to pass a rehearsal.

Treat a retry as a separate run or attempt. Record both outcomes; a later pass does not explain an earlier failure.

### Required-check rollout

Record hosted results in the [Android SSH CI checklist](progress/07-android-ssh-ci.md). Observe `android-ssh` on PRs and `main` before making it required. It is not a required check yet. Only after stability is established and the owner explicitly authorizes a repository settings change should an authorized operator add it to the applicable branch rules. Confirm the exact check name and behavior on a PR before and after the change. Do not weaken existing required checks or change settings as part of a rehearsal.

## Approve and push the release tag

1. Complete the exact-SHA [Android SSH rehearsal](#verify-android-ssh-before-tagging). Review the release commit, release notes, and supported environments. Confirm that the tag and GitHub Release, including a draft, do not exist. Confirm that the Maven version is unpublished and has no active or unresolved Central deployment.
2. Confirm that repository rules prevent updates and deletions of the release tag. The workflow checks the tag before each write, but cannot lock it across GitHub and Central requests. Configure tag rules separately with owner approval if they are missing.
3. Obtain explicit owner approval for the unused, suffix-free `v0.MINOR.PATCH` tag and the rehearsed `release_sha`. Set `release_tag` to the approved tag. Keep `release_sha` unchanged. With `origin` pointing to `yDog-1/herdr-kt`, verify that `main` still points to `release_sha`, then create and push only the approved tag:

   ```sh
   main_ref=$(git ls-remote --exit-code origin refs/heads/main) &&
     test "${main_ref%%[[:space:]]*}" = "${release_sha:?Set the rehearsed SHA}" &&
     git tag -a "${release_tag:?Set the approved tag}" "$release_sha" -m "herdr-kt ${release_tag#v}" &&
     git push origin "refs/tags/$release_tag"
   ```

4. In **Actions**, check that **Start SDK release** dispatched **Publish SDK release** on `main` for the tag. The dispatcher runs only for a newly created tag on the canonical repository and its first attempt. It requires an annotated, suffix-free tag at the current main tip. The release workflow also requires the tag to peel to the dispatch SHA. If `main` advances before dispatch, the release stops before publication. Stop and return to the owner for a new release plan. Do not move the tag or dispatch from the tag ref.

   To use the manual fallback, first wait for any dispatcher run for this tag to finish. Confirm that the dispatcher did not start a release run. If the dispatch result is uncertain, stop and reconcile it before starting another run. In **Actions**, select **Publish SDK release**, select `main`, and enter the existing tag in the `tag` input, including the `v`. A past tag push is not replayed automatically. Do not rerun the dispatcher or use the fallback to repeat an uncertain publication. Follow the recovery procedure below.

## Review the candidate and verify publication

1. Wait for CI on the dispatch SHA and for the workflow to build the unsigned candidate once. Independent consumers test that exact candidate with live JVM and Android checks. Lack of KVM or a missing runtime check blocks release.
2. Review the CI and runtime results and the unsigned artifact linked by `central-promotion`. Check `rehearsal.json` and its SHA-256 against the candidate job summary. Confirm in Portal that no earlier run left a deployment for this version. The owner approves `central-promotion` once for this exact candidate. Record the tag, version, commit, run ID, attempt, unsigned artifact ID, and record SHA-256 in the approval comment. The approval authorizes signing, staging, and conditional public promotion of only that candidate in the original attempt. There is no second review after staging.
3. The job verifies the unsigned record and contents, signs once, and checks the ZIP in a separate public-key-only keyring. It retains the ZIP and `signed.json` before checking that all three public coordinates are unpublished. The workflow rechecks the remote annotated tag against the dispatch SHA before the Central upload and again before promotion. It submits the exact ZIP once as `USER_MANAGED` and retains `deployment.json` with the returned UUID and ZIP SHA-256 before polling. After validation, it rechecks the record and ZIP. Only a fresh `VALIDATED` status for the same UUID and coordinates permits the single publish request. Central must acknowledge that request with HTTP 204. If the request fails or its outcome is unconfirmed, stop without retrying.
4. After Central acknowledges the request, the workflow checks Portal status separately. A status error produces a warning but does not block `verify-public`. This job uses no Central credentials. It downloads the signed artifact by ID, verifies its record and ZIP hash, and compares every public payload and detached signature with the retained ZIP. Missing or different public bytes still block the release, even if Portal reports `PUBLISHED`.
5. After public byte verification passes, the workflow rechecks the remote tag and creates a normal GitHub Release for that tag without the prerelease flag. Check that the release includes generated notes, the 0.x limitations, and version-specific Maven Central coordinates and links for `jp.ydog.herdr-kt:herdr-kt`, `jp.ydog.herdr-kt:herdr-kt-jvm`, and `jp.ydog.herdr-kt:herdr-kt-android`. Do not attach duplicate Maven artifacts to the GitHub Release.
6. Record the tag, release SHA, run, artifact IDs, hashes, deployment UUID, and verification results before the artifacts expire. Verify public dependency resolution from a [fresh consumer](progress/07-release-roadmap.md#preview-3-review-the-preview-and-approve-public-promotion-separately).

## Recover without repeating a write

Do not use **Re-run failed jobs** to recover publication. The workflow allows production writes only on the original attempt and rejects a rerun as a release result. A timeout, cancelled run, or failed step does not establish that Central rejected a write.

In [run 49793010444](https://github.com/yDog-1/herdr-kt/actions/runs/49793010444), signing succeeded for `0.1.0-alpha.2`, but the staging log reported `upload did not return a confirmed deployment UUID`. Promotion did not run. The owner checked Portal and confirmed no `0.1.0-alpha.2` deployment was present. Do not retry or resume that run. The Portal check is not authorization to publish. Any new release requires a fresh dispatch and owner approval of the new candidate.

In [run 50705144316](https://github.com/yDog-1/herdr-kt/actions/runs/50705144316), Central published `0.1.0`, but the status poll reported an error and the workflow skipped public verification. The Portal response was not retained. A read-only check matched every public payload and signature against the signed ZIP from attempt 1. The [GitHub Release](https://github.com/yDog-1/herdr-kt/releases/tag/v0.1.0) was created separately from the existing tag. No Central write was repeated.

See the [`v0.2.0` incident record](progress/07-central-validation-status.md#v020-incident) for a validation check that stopped before promotion.

- **Upload uncertain or validation interrupted:** Inspect Portal for `herdr-kt-<version>`. Use the deployment ID in the staging summary or record if present. If it is missing, reconcile the Portal deployment ID with the exact run, upload time, coordinates, and retained ZIP before assuming it is the same upload. Never promote based solely on a matching name or version. If you cannot establish which ZIP Central received, stop and escalate to the owner or Central support. Do not dispatch a replacement until the owner has ruled out an existing deployment or resolved it explicitly.
- **Promotion uncertain or skipped:** Inspect the status of that exact deployment ID in Portal. If it is publishing or published, do not publish again. Verify the public bytes when they are available. If the deployment is validated, obtain separate owner authorization for recovery using the same ID and independently verified ZIP binding. In **Deployments**, use the action on the existing deployment. Do not use the **Publish Component** upload form. There is no resume-upload path and no automatic recovery promotion.
- **Public verification fails:** Retain the deployment record and signed ZIP. If Central has published different bytes, report the discrepancy and coordinate a new version. Do not try to overwrite a published version. For delayed public availability, run `python3 scripts/release/central-publisher.py verify-public VERSION ZIP ZIP_SHA256` from the release checkout with the original signed ZIP and independently recorded hash. Do not rerun publication.
- **GitHub Release missing or creation uncertain:** Check whether the release already exists for the tag. Do not rerun the protected job or repeat any Central write. If a GitHub Release is still missing, recover separately only after the owner confirms the public Maven Central payloads and detached signatures match the retained ZIP and authorizes recovery. Recheck that the existing annotated tag still points to the verified commit before creating the GitHub Release. Do not create or change the tag during recovery.
