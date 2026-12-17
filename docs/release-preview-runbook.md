# Publish an early-access preview

Use [Publish early-access preview](../.github/workflows/release-preview.yml) for an unpublished `0.1.0-alpha.N`. The [alpha.2 preview](progress/07-alpha2-publication.md) is already public. Do not dispatch for that version. This workflow does not publish on merge, accept a stable release, or authorize a release on its own. The [unsigned rehearsal](../.github/workflows/release-candidate.yml) remains separate. [Run 49785789339](https://github.com/yDog-1/herdr-kt/actions/runs/49785789339) was an unsigned `0.0.0-alpha.0` rehearsal, not a release candidate to sign or upload.

The [early-access policy](spec/release.md#approved-early-access-preview) limits claims to the tested Linux x86-64 JVM local-process and Android API 36 x86-64 emulator SSH paths against Core `0.1.23`. The SDK is unofficial and unstable. The preview does not establish full conformance or satisfy the [1.0 acceptance criteria](spec/release.md#final-acceptance).

## Check the protected release environment

Use the existing `central-promotion` GitHub Actions environment in `yDog-1/herdr-kt`. Confirm that it allows only the exact `main` branch and no tags, lists `yDog-1` as the sole required reviewer, and disallows administrator bypass. If the owner dispatches, leave **Prevent self-review** off so the owner can approve the job. If an authorized operator dispatches instead, enable **Prevent self-review**. Dispatch does not count as approval. Stop if any required protection is missing. The YAML reference does not configure these rules.

Keep `RELEASE_INTEGRATION=central-promotion`. Before dispatch, the owner or authorized operator configures these values in the same environment:

| Setting | Value |
| --- | --- |
| Secret `CENTRAL_TOKEN_BASE64` | Copy the **Username : Password (base64)** value directly from the [Portal User Token page](https://central.sonatype.com/usertoken) for a dedicated, expiring token authorized for `jp.ydog`. Paste only that value, without a `Bearer` prefix, quotes, or spaces. Do not encode it again. Base64 is not encryption; protect this value like the password. |
| Variable `RELEASE_GPG_FINGERPRINT` | Verified full 40-hex-digit public primary fingerprint. |
| Secret `RELEASE_GPG_PRIVATE_KEY` | Dedicated armored private signing key, not the one-release key from `0.1.0-alpha.1`. |
| Secret `RELEASE_GPG_PASSPHRASE` | Single-line passphrase for that key, at most 400 bytes. |

The workflow no longer uses `release-signing` or `central-staging`. Do not set release variables or secrets at the repository or organization level. Never put credentials in dispatch inputs, workflow files, logs, or artifacts. Only the signer step receives the signing secrets. Only the Central upload, status, and promotion steps receive the Portal token. `USER_MANAGED` defers publication without limiting what the token can do. Verify the namespace status and the release public key's availability to Central before dispatch.

## Dispatch and review

1. Review the release SHA, release notes, and supported environments. Do not dispatch for a version with an active or unresolved Central deployment. From **Actions**, run **Publish early-access preview** on protected `main` with the unpublished version. The workflow runs CI on the dispatch SHA and builds the unsigned candidate once. Independent consumers test that candidate with live JVM and Android checks. Lack of KVM or a missing runtime check blocks release.
2. Review the CI and runtime results and the unsigned artifact linked by `central-promotion`. Check `rehearsal.json` and its SHA-256 against the candidate job summary. Confirm in Portal that no earlier run left a deployment for this version. The owner approves `central-promotion` once for this exact candidate. Record the version, commit, run ID, attempt, unsigned artifact ID, and record SHA-256 in the approval comment. The approval authorizes signing, staging, and conditional public promotion of only that candidate in the original attempt. There is no second review after staging.
3. The job verifies the unsigned record and contents, signs once, and checks the ZIP in a separate public-key-only keyring. It retains the ZIP and `signed.json` before checking that all three public coordinates are unpublished. It submits the exact ZIP once as `USER_MANAGED` and retains `deployment.json` with the returned UUID and ZIP SHA-256 before polling. After validation, it rechecks the record and ZIP. Only a fresh `VALIDATED` status for the same UUID and coordinates permits the single publish request. The job waits for `PUBLISHED` and records the status in the run summary.
4. Wait for the credential-free `verify-public` job. It downloads the signed artifact by ID, verifies its record and ZIP hash, and compares the public payloads and detached signatures with the retained ZIP. Portal status alone does not prove public availability or byte equality. Record the release SHA, run, artifact IDs, hashes, deployment UUID, and verification results before the artifacts expire. Verify public dependency resolution from a [fresh consumer](progress/07-release-roadmap.md#preview-3-review-the-preview-and-approve-public-promotion-separately).

## Recover without repeating a write

Do not re-run the protected publish job. Production writes are restricted to the original attempt. A timeout, cancelled run, or failed step does not establish that Central rejected a write.

In [run 49793010444](https://github.com/yDog-1/herdr-kt/actions/runs/49793010444), signing succeeded for `0.1.0-alpha.2`, but the staging log reported `upload did not return a confirmed deployment UUID`. Promotion did not run. The owner checked Portal and confirmed no `0.1.0-alpha.2` deployment was present. Do not retry or resume that run. The Portal check is not authorization to publish. Any new release requires a fresh dispatch and owner approval of the new candidate.

- **Upload uncertain or validation interrupted:** Inspect Portal for `herdr-kt-<version>`. Use the deployment ID in the staging summary or record if present. If it is missing, reconcile the Portal deployment ID with the exact run, upload time, coordinates, and retained ZIP before assuming it is the same upload. Never promote based solely on a matching name or version. If you cannot establish which ZIP Central received, stop and escalate to the owner or Central support. Do not dispatch a replacement until the owner has ruled out an existing deployment or resolved it explicitly.
- **Promotion uncertain:** Inspect the status of that exact deployment ID in Portal. If it is publishing or published, do not publish again; verify the public bytes when they are available. If the deployment is still validated, any recovery promotion must be separately authorized by the owner, using the same ID and independently verified ZIP binding. There is no resume-upload path and no automatic recovery promotion.
- **Public verification fails:** Retain the deployment record and signed ZIP. If Central has published different bytes, report the discrepancy and coordinate a new version. Do not try to overwrite a published version. For delayed public availability, retry only the credential-free public verification job, or run `python3 scripts/release/central-publisher.py verify-public VERSION ZIP ZIP_SHA256` from the release checkout with the original signed ZIP and independently recorded hash.
