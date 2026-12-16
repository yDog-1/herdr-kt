# Local preview candidate review

The reviewed `0.1.0-alpha.1` candidate is unsigned, local, unpublished, and held. It is not selected for signing or upload. This review does not authorize production signing, staging upload for validation, or public promotion. It does not establish full conformance or final acceptance. The policy record does not change or rebuild the candidate.

A required credential-containment check failed. It also found incomplete attribution for third-party assets embedded in all Dokka documentation JARs. No candidate is eligible for signing or upload until both issues are corrected and a new candidate is built and retested. Preserve the held bundle's bytes and historical evidence; verification of a replacement must use the new bundle. The owner-approved preview policy remains in effect independently of this hold.

## Candidate identity

- Source commit: `1b298c6578b576a1df8b8770806fabfdbd7a4e65`.
- Source tree: `bb571f95a558fca2769bff2906ded56f2efcc1f6`.
- Reviewed `manifest.json` SHA-256: `58172216b13db97549e6b2af8c2c6c128fa7c26d8502c8b521213eaf3c8fc000`.
- JVM JAR SHA-256: `ce5dd1381f312b30984470b1dfa16b9c1f342d7639cd3f5a6e1e4ac000e3c2c5`.
- Android AAR SHA-256: `c0e600430f3004cc61df123da7f1c1bbc9507ea47fb8934fbe7d010e82636d9b`.
- Core: `v0.1.23`, commit `d21484342a1431b018f41e753b328ad049983649`. The Linux x86-64 archive SHA-256 is `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`.

The unsigned manifest detects changes against its recorded hashes. It does not prove authenticity. The older candidate from `cebf17097c8b0c0a0b3f86e21db4ffaefdb15f67` had manifest SHA-256 `aa42d06a12c3bfc9b6ad1c72e24b0e5a3b9ce70a2d0ea9fe62128f78e04d3193`. Do not substitute that bundle for the held candidate.

## Evidence

[Hosted CI run 49672200235](https://github.com/yDog-1/herdr-kt/actions/runs/49672200235) tested the same source tree. The local review built the retained bundle with JDK 17, Android enabled, and `-PreleaseDocs=true`. The following checks passed on that bundle:

- A separate Linux x86-64 JVM consumer ran against pinned Core. The sample exercised terminal input and output, an expected RPC rejection, and disconnect. The lifecycle fixture observed the Core daemon exit.
- An Android API 36 x86-64 emulator consumed the retained AAR without republishing. Codec controls passed, a changed SSH host key was rejected, and framed hello and typed `server.status` succeeded over SSH to pinned Core.
- Metadata checks passed for three POMs, and notice-presence checks passed for nine archives. The notice checks did not establish complete attribution. Manifest verification and complete file-hash comparisons passed before and after consumption and the Central test.
- Six local Central ZIP tests passed with disposable credentials. One checked the retained candidate payload and sidecars with a public-only test keyring. Five used synthetic candidates. No test-signed ZIP was retained for release.

The build warning search found no previous `Couldn't resolve link` or `KnownHostsFile` warning. It did not prove that every documentation link resolves. Gradle reported deprecated features; their individual causes were not measured.

The primary workspace's ignored `.audit/preview-1b298c65/REPORT.md` records the exact commands and logs. That workspace evidence is not a permanent release artifact. To reproduce the local build and consumer checks, use the [local preview bundle instructions](../scripts/release/consumer/README.md#local-preview-bundle). The Core fixture downloads the checksum-pinned archive even when Nix and Gradle run offline.

## Policy and remaining checks

The owner approved the [limited early-access policy](spec/release.md#approved-early-access-preview), selected Maven Central, and retained group `jp.ydog.herdr-kt`. The owner reports that `jp.ydog` is Verified in Central Portal. The policy confines preview claims to Linux x86-64 JVM local-process and Android API 36 x86-64 emulator SSH against Core `0.1.23`. It does not establish support for other devices, operating systems, Core versions, or the entire API.

After the issues above are corrected and a new candidate is built and retested, review the release notes, the exact new bundle, and the pre-upload [preview gates](progress/07-release-roadmap.md#preview-3-review-the-preview-and-approve-public-promotion-separately). Resolve pending correctness defects in promised paths. Missing, skipped, or failed required candidate checks block publication. Full KDoc coverage, full conformance, upstream regeneration and regression acceptance, and an independent transitive dependency and license review remain open. The local ZIP tests do not establish production signing or Portal validation.

Obtain separate owner authorization for production signing, staging upload for validation, and public promotion. After authorized public promotion, resolve the exact public coordinates in a fresh consumer and compare available artifacts with the reviewed bundle. Do not overwrite published bytes. The [final acceptance criteria](spec/release.md#final-acceptance) remain unchanged. The [release checklist](progress/07-release.md) remains open.
