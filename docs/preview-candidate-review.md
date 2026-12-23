# Local preview candidate review

This review covers only the earlier unsigned `0.1.0-alpha.1` bundle identified below. That bundle remained local and was not approved for signing or upload. Maven Central serves a different build. See the [preview publication record](progress/07-preview-publication.md) for its source and verification.

A required credential-containment check failed on the held bundle. Attribution for third-party assets in its Dokka documentation JARs was incomplete. Results below apply only to these historical bytes.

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

For a new rehearsal, use the [local candidate procedure](central-preview.md#rehearse-with-a-local-candidate). That procedure uses the current scripts and does not reproduce this historical bundle. The Core fixture downloads the checksum-pinned archive even when Nix and Gradle run offline.

## Policy and limits of this review

The owner approved the [limited early-access policy](spec/release.md#approved-early-access-preview), selected Maven Central, and retained group `jp.ydog.herdr-kt`. The owner reports that `jp.ydog` is Verified in Central Portal. The policy confines preview claims to Linux x86-64 JVM local-process and Android API 36 x86-64 emulator SSH against Core `0.1.23`. It does not establish support for other devices, operating systems, Core versions, or the entire API.

The local ZIP tests did not establish production signing or Portal validation for this bundle. This review did not establish full conformance or final acceptance. The [preview gates](progress/07-release-roadmap.md#preview-3-review-the-preview-and-approve-public-promotion-separately) and [final acceptance criteria](spec/release.md#final-acceptance) remain unchanged.
