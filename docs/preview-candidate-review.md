# Local preview candidate review

This page records local review evidence, not a release decision. The candidate is unpublished and has not passed the project preview or final acceptance gates. The evidence applies to the named candidate only, not to this documentation commit or a later build.

## Candidate and observations

The independent review built `0.1.0-alpha.1` from commit `cebf17097c8b0c0a0b3f86e21db4ffaefdb15f67`, tree `10a233516123d25e06588eeafa37a58f651bcc90`. The PR-head source landed as commit `016a6d11` with the same tree, and all CI checks for #184 passed. The review used JDK 17, Android artifacts, and `-PreleaseDocs=true`. The retained bundle's `manifest.json` SHA-256 was `aa42d06a12c3bfc9b6ad1c72e24b0e5a3b9ce70a2d0ea9fe62128f78e04d3193`. The unsigned manifest checks integrity, not authenticity. The review verified the manifest before and after consumption and observed identical file hashes.

The review reported these local checks on that bundle:

- Metadata and notice checks passed for three POMs and nine archives. An earlier candidate lacked archive notices, so check the exact future bundle again.
- A separate JVM consumer ran the usage sample on Linux x86-64 against checksum-verified Core `0.1.23`. It exercised terminal input and output, an expected RPC rejection, and disconnection. The fixture observed the Core daemon exit.
- An Android API 36 x86-64 emulator consumed the packaged AAR without republishing. Codec controls passed, a changed SSH host key was rejected, and framed hello and typed `server.status` succeeded over SSH to checksum-verified Core `0.1.23`.
- Six local Central ZIP tests used disposable signing credentials, with independent public-key-only verification of the 16 unchanged component files. The three POMs' direct dependencies had reachable public Central POMs. Neither observation establishes production signing, Central Portal validation, or a full transitive dependency audit.

The Dokka build reported an unresolved `java.io.IOException` link in `KnownHostsFile.load`. The source now uses a literal name, but confirmation in generated documentation is deferred to a fresh candidate. Nonempty generated HTML alone does not verify links. See [API entry points](api.md).

The observations are summarized from the workspace audits `.audit/ship-177-178/preview-release-evidence.md` and `.audit/preview-cebf170/REPORT.md`. These ignored working files are not permanent release artifacts. The latter records the commands, logs, candidate identity, and environment. To build and consume a fresh bundle, use the [local preview bundle instructions](../scripts/release/consumer/README.md#local-preview-bundle). The Android SSH fixture needs network access to download the pinned Core archive even when Nix and Gradle run offline.

## Policy and impact

The [release roadmap](progress/07-release-roadmap.md) proposes a limited 0.x preview to let integrators evaluate the SDK against pinned Core before full conformance. The SDK is unofficial, its API may change, and the tested emulator and Linux environments do not establish support for other devices, operating systems, Core versions, or the entire API. Full acceptance and the 1.0 stability commitment remain separate requirements. A limited preview tier changes the impact of the existing completion policy and requires explicit owner approval; the roadmap is a proposal, not that approval.

The owner chose to retain the `jp.ydog` namespace and prepare for Maven Central with group `jp.ydog.herdr-kt`, artifacts `herdr-kt`, `herdr-kt-jvm`, and `herdr-kt-android`, and proposed version `0.1.0-alpha.1`. That choice does not establish registry namespace control, approve the preview policy, or authorize staging or public upload. Sonatype namespace verification for `jp.ydog` remains necessary. An observed public 404 for the three candidate POM paths does not prove namespace ownership or absence of private staging.

## Open decisions and checks

No item below is represented as passed for an eventual release candidate:

- Obtain explicit owner approval of the preview policy and its impact, registry, coordinates, access model, and upload authority. Verify the namespace with the chosen registry. Obtain separate authorization before staging or publication.
- Review a fresh named candidate and its release notes. Build once, record its commit, Core identity and artifact hashes, and verify metadata, variants, transitive dependencies, notices, and registry-required signatures and checksums on that exact bundle. Production signing and registry format acceptance remain unverified.
- Require all applicable CI jobs to pass on that same candidate. Run the roadmap's build, strict pinned-Core suite, SSH E2E, Android runtime, independent consumer, host-key, credential-containment, cleanup, and applicable data-integrity checks. Verify a bounded failure and cleanup on each claimed JVM local and Android SSH path. Missing, skipped, or failed required checks block publication. Do not infer a candidate-wide pass from the local observations above.
- Resolve any pending correctness fix in a path the preview promises before publication. Review other relevant defects and coverage gaps. The audit's pinned-Core report recorded partial and unmapped official cases and exited nonzero; it is not full conformance. KDoc coverage remains incomplete, and the generated-link correction needs fresh-candidate confirmation.
- Complete upstream regeneration and regression acceptance against supported versions. Change detection alone does not establish that acceptance.
- After separately authorized publication, resolve the exact public coordinates in a fresh consumer and compare available artifacts to the reviewed bundle. No external upload or registry resolution is claimed here.

The [release requirements](spec/release.md) and [release checklist](progress/07-release.md) remain authoritative. This page does not change their status or authorize credentials, key creation, signing, upload, or a release.
