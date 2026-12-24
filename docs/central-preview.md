# Central Portal procedure for `0.1.0-alpha.1`

The [published preview](progress/07-preview-publication.md) is already available from Maven Central. The signing and staging steps below are a historical reference for `0.1.0-alpha.1`, not instructions to publish it again. Do not rebuild, re-upload, or replace the published artifacts.

[`central-bundle.py`](../scripts/release/central-bundle.py) requires `--version` for every command. Use the exact non-`SNAPSHOT` SemVer selected for the candidate, not a version read from the retained manifest. The tool does not decide whether a version is eligible for preview or stable release.

The local commands do not contact Central Portal, publish a key, or upload anything. The owner reports that `jp.ydog` is Verified in Central Portal. Local checks and policy approval do not authorize production signing, staging upload for validation, or public promotion.

## Keep the project coordinates

The owner chose the Central namespace `jp.ydog`. Keep the full Maven group `jp.ydog.herdr-kt` under that namespace:

| Coordinate | Main artifact |
| --- | --- |
| `jp.ydog.herdr-kt:herdr-kt:0.1.0-alpha.1` | Kotlin Multiplatform root JAR |
| `jp.ydog.herdr-kt:herdr-kt-jvm:0.1.0-alpha.1` | JVM JAR |
| `jp.ydog.herdr-kt:herdr-kt-android:0.1.0-alpha.1` | Android AAR |

An authorized operator must confirm the current namespace status before staging. If Central requires verification again, follow [Central's namespace verification instructions](https://central.sonatype.org/register/namespace/#by-dns). Do not change DNS without separate authorization.

Keep account access, tokens, private keys, and passphrases with the authorized operator. Do not share them in chat, issues, logs, the repository, or the ZIP. The local tool needs no Portal account or token.

## Rehearse on GitHub Actions without publishing

Use this rehearsal only after the workflow merges and `main` has an active branch protection rule or ruleset. If GitHub reports the dispatch ref as unprotected, both CI and the candidate job are blocked. Do not remove the protection check to run the rehearsal.

1. Obtain the full current `main` SHA from the canonical remote. Set `dispatch_sha` to that SHA and `version` to `0.0.0-alpha.0` for an initial exercise, or to the intended release version for a pre-tag rehearsal. The workflow accepts a suffix-free `0.MINOR.PATCH` version or a SemVer prerelease without build metadata or `SNAPSHOT`. Dispatch from protected `main` with both inputs:

   ```sh
   gh workflow run release-candidate.yml -R github.com/yDog-1/herdr-kt --ref main \
     -f version="${version:?Set the candidate version}" \
     -f expected_sha="${dispatch_sha:?Set the full main SHA}"
   ```

   The SHA input must match the dispatch SHA and checkout HEAD. The workflow fails closed on a mismatch. Do not upload a rehearsal artifact to Central.
2. Record the dispatch SHA, ref, version, run ID, and attempt. Confirm that the `gate`, called `ci`, and `candidate` jobs passed. Confirm that all called CI jobs (`build`, `jvm-core`, `ssh-e2e`, and `android-ssh`) passed on that SHA. A skipped job is not a pass. Confirm that the candidate job passed preflight, archive notices, POM and static API docs, the live JVM lifecycle, and both packaged Android probes. Look for the KVM check, the codec controls, `MAVEN_ANDROID_SSH_HOST_KEY_REJECTED`, and `MAVEN_ANDROID_SSH_CORE_PASS`.
3. Record the GitHub artifact ID and digest for `unsigned-candidate-<run-id>-<attempt>`. Download that artifact from that attempt. If a required check failed or skipped, stop. The job does not upload an unverified candidate. Use the job log to diagnose the failure. Do not disable KVM or either Android probe to obtain an artifact.
4. Check the download from a checkout at the dispatch SHA. Set the expected values from the dispatch and the job log, not from the download. Replace the placeholders below with those values. The candidate job prints the record checksum after the candidate checks.

   ```sh
   artifact_dir=/absolute/path/to/extracted-artifact
   # Set version, dispatch_sha, run_id, run_attempt, and reviewed_record_sha256 from the run.
   printf '%s  %s\n' "$reviewed_record_sha256" "$artifact_dir/rehearsal.json" | sha256sum --check --strict &&
     GITHUB_REPOSITORY=yDog-1/herdr-kt GITHUB_REF=refs/heads/main GITHUB_SHA="$dispatch_sha" \
     GITHUB_RUN_ID="$run_id" GITHUB_RUN_ATTEMPT="$run_attempt" GITHUB_JOB=candidate \
     python3 scripts/release/rehearsal-manifest.py verify "$version" \
       "$artifact_dir/candidate" "$artifact_dir/rehearsal.json"
   ```

The record binds the run identity and Core pin to the bundle manifest hash. That manifest lists the hashes of every retained file. Neither manifest is a signature. Keep the original job log as independent evidence. Before tagging, check the canonical remote `main` tip again. If it differs from the rehearsed SHA, stop and rehearse the new intended commit. See the [release runbook](release-preview-runbook.md#verify-android-ssh-before-tagging) for the full pre-tag procedure.

The candidate job uses Ubuntu 22.04 x86-64 and requires working KVM. The hosted image provides OpenSSH and Linux utilities. The exact Nix installer action uses Nix 2.34.0; `flake.lock` pins JDK 17 and the tools and system image for Android API 36 x86-64. This uses the same Android shell as the local fixtures. Exact Action tags and `actions.lock` pin checkout, Nix setup, and workflow artifact retention. The called CI workflow verifies the lock. The runner image itself receives updates within the `ubuntu-22.04` label. Record the actual image revision from the job log.

The job needs network access for build dependencies and the checksum-pinned Core archive. It has no production environment, signing key, Portal token, or publishing step. A passing rehearsal is not approval to sign or publish. Record the result in the [POST-1 evidence](progress/07-release-cd-rehearsal.md).

## Rehearse with a local candidate

Do not sign or upload the [earlier held bundle](preview-candidate-review.md#candidate-identity). Use the [preview gates](progress/07-release-roadmap.md#preview-3-review-the-preview-and-approve-public-promotion-separately) to review a new candidate.

Run from the repository root on Linux x86-64 with user and PID namespaces and KVM. Use the [Android Nix shell](../README.md#use-the-android-tools) or provide JDK 17, Python 3.10 or later, OpenSSH tools, and Android SDK 36 with an API 36 x86-64 emulator image. Set `JAVA_HOME` and `ANDROID_HOME`. Make `adb`, `avdmanager`, and `emulator` available on `PATH`. Set `candidate` to an absolute path that does not exist yet, and set `version` to the unpublished rehearsal version.

```sh
ANDROID_RELEASE_SMOKE=true bash scripts/release/verify-maven.sh build \
  "${candidate:?Set the candidate directory}" "${version:?Set the expected version}" -PreleaseDocs=true &&
  ANDROID_RELEASE_DEVICE=true bash scripts/release/verify-maven.sh consume-live "$candidate"
```

`consume-live` uses the same retained bundle for the JVM lifecycle sample and the Android emulator checks. It does not build another publication. Preflight checks the bundle but does not test Gradle variant resolution. Record the source commit, Core pin, manifest SHA-256, and verification results. The unsigned manifest detects changes against its recorded hashes. It does not prove who built or reviewed the candidate.

Run preflight with the same directory and expected version:

```sh
python3 scripts/release/central-bundle.py preflight "$candidate" --version "$version"
```

Preflight verifies the manifest and its hashes, the required Central payload, and the version and variant references. It does not use GnuPG or write a ZIP. Stop if preflight fails. Then check the publication metadata and rehearse signing with `gpg` and `gpgconf` on `PATH`:

```sh
python3 scripts/release/tests/publication-metadata.py "$candidate/repository"
CENTRAL_TEST_CANDIDATE="$candidate" CENTRAL_TEST_VERSION="$version" \
  python3 -m unittest discover -s scripts/release/tests -p 'test_central_bundle.py' -v
```

The test generates a disposable key in a private temporary GnuPG home and removes the home and ZIP when it finishes. It checks the archive against the actual candidate bytes. Do not upload an archive signed with a rehearsal key or publish that key.

The ZIP contains only the three version directories under `jp/ydog/herdr-kt/`. It includes each POM, `.module` file, main archive, sources JAR, and javadoc JAR, plus the root publication's Kotlin tooling metadata. The Android variant depends on the Gradle module metadata, so keep the `.module` files unchanged. Every component file has a detached ASCII-armored `.asc` signature and hex `.md5` and `.sha1` sidecars. The ZIP excludes the retained manifest, repository indexes such as `maven-metadata.xml`, Gradle's local checksum files, and other unlisted files. See the [Portal bundle layout](https://central.sonatype.org/publish/publish-portal-upload/) and [Central's signature and checksum requirements](https://central.sonatype.org/publish/requirements/#provide-file-checksums).

## Historical production signing procedure

Production signing required an eligible `0.1.0-alpha.1` bundle and separate owner authorization. The instructions below record that procedure; do not run them for a published version. Do not rebuild the reviewed candidate or run the command with a release key for a rehearsal. Use an approved primary key that can sign. A signing subkey is not accepted. Use the primary key's full 40-hex-digit fingerprint and the path to an existing local GnuPG home. The tool ignores `gpg.conf`, disables key retrieval, and delegates private-key access and any passphrase prompt to GnuPG and its local agent. Do not put a secret key or passphrase on the command line.

Set `candidate` as above to the eligible new bundle, not the held bundle. Copy its manifest SHA-256 from its review record into `reviewed_manifest_sha256`. Before signing, compare that value with the SHA-256 of the retained `manifest.json`. Stop if they differ or the new candidate's review record is missing. Do not use a freshly computed digest as the expected value.

Set `gnupg_home` and `fingerprint` locally. Choose a new `.zip` path in a private directory outside the candidate and the GnuPG home. The output filesystem must support hard links so the tool can install the checked ZIP without replacing an existing file.

```sh
zip=/absolute/path/to/herdr-kt-0.1.0-alpha.1-central.zip
printf '%s  %s\n' "${reviewed_manifest_sha256:?Set this from the candidate review}" "$candidate/manifest.json" |
  sha256sum --check --strict &&
  python3 scripts/release/central-bundle.py assemble "$candidate" "$zip" \
    --version 0.1.0-alpha.1 --gnupg-home "$gnupg_home" --fingerprint "$fingerprint" &&
  python3 scripts/release/central-bundle.py check "$candidate" "$zip" \
    --version 0.1.0-alpha.1 --gnupg-home "$gnupg_home" --fingerprint "$fingerprint" &&
  sha256sum "$zip"
```

`check` only needs the signer's public key in the supplied local GnuPG home. Record the ZIP SHA-256, candidate manifest SHA-256, and signer fingerprint. A successful check verifies the entry list, payload bytes, required checksums, and binary-document signatures from the chosen primary key. It does not verify namespace ownership, public key discoverability, Central's validation, or the full preview acceptance criteria.

## Historical staging and publication procedure

These steps record the manual procedure for the first preview. Do not repeat them for `0.1.0-alpha.1`.

1. **Upload to staging only after owner authorization.** Confirm `jp.ydog` is **Verified**, the pre-upload candidate checks passed, and the ZIP matches its reviewed SHA-256. Ensure Central can retrieve the release signer's **public** key using a [supported key server](https://central.sonatype.org/publish/requirements/gpg/#distributing-your-public-key). Any public-key distribution is a separately authorized operator action. Never distribute the private key.
2. In the [Portal bundle upload form](https://central.sonatype.org/publish/publish-portal-upload/), submit the reviewed ZIP as a user-managed deployment. The upload form calls the submission button **Publish Component**. This starts validation, not public release. Record the deployment ID, review **Validation Results**, and stop. If validation fails, do not proceed to publication.
3. **Promote publicly only after separate owner authorization.** After the owner reviews the validated deployment and authorizes public promotion, use **Publish** on that deployment. After sync, resolve the exact coordinates in a fresh consumer and compare the published component bytes with the retained candidate. Do not replace a published version. Fix any defect in a new version.
