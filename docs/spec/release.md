# Release requirements

## User documentation and compatibility

Document usage and the Gradle dependency setup in the project README. List supported Core versions, OSes, protocol generations, and SSH setup. Include examples of basic RPC calls, events, terminal attach, disconnection, and error handling. Publish KDoc, the API reference, tested environments, known limitations, and the changelog.

Version the SDK separately from Core. Follow SemVer for the SDK. Claim support only for tested versions and environments. Keep the compatibility table in `docs/compatibility.md` current. Matching schemas do not guarantee matching wire capabilities.

## Distribution

Build Maven artifacts for Kotlin/JVM and Android. In a clean consumer project, resolve the SDK from a local Maven repository or a staging repository, compile the sample, and run it. The project owner chooses the group ID and publication destination.

If credentials or publishing permissions are missing, prepare the distributable artifacts and report that they are unpublished. Upload only after the project owner approves and credentials are available. Do not create accounts or publish externally without authorization. Development completion and external publication are separate.

## Approved early-access preview

The owner approved an unofficial, unstable JVM and Android early-access tier for the proposed `0.1.0-alpha.1` release. It lets integrators evaluate the SDK against pinned Core before full conformance is established. The API can change, and the preview does not promise full conformance or support for unverified features and environments.

Claims for this preview are limited to the tested Linux x86-64 JVM local-process path and Android API 36 x86-64 emulator SSH path against Core `0.1.23`. Record the exact candidate, checks, and gaps using the [release runbook](../release-preview-runbook.md#review-the-candidate-and-verify-publication). The [earlier candidate review](../preview-candidate-review.md) applies only to the held unsigned alpha.1 bundle. The owner selected Maven Central and retained the group `jp.ydog.herdr-kt`. The owner reports that `jp.ydog` is Verified in Central Portal.

The published alpha versions retain their original versions and claims. The same early-access limits apply to suffix-free 0.x SDK releases. A normal GitHub Release for a 0.x tag does not establish API stability, broaden the tested environments, or change the final acceptance criteria for 1.0.

Policy approval does not authorize a production release. The first manual preview used separate approvals for signing, staging upload, and public promotion. The later alpha process allowed one protected deployment approval for the exact verified candidate.

For a suffix-free 0.x release, the owner must explicitly approve the exact tag and commit before anyone creates or pushes the annotated tag. A new tag push starts the release workflow on protected `main` when the tag is annotated and points to the current main tip. The [release runbook](../release-preview-runbook.md) also permits manual dispatch as a fallback. The tag must peel to the dispatch SHA. The separate protected promotion approval remains required before publication.

The owner separately approves one `central-promotion` deployment for the exact verified candidate. That approval covers signing, a single staging upload, and promotion only after Central validates that deployment. Recheck the tag before each Central write. Reconcile an unconfirmed write without an automatic retry. Create the normal GitHub Release only after public Maven Central byte verification passes and the tag is checked again.

## Licensing

Check the licenses and the presence of NOTICE files at the pinned Core and App revisions. The original plan assumes Apache License 2.0. For ported or redistributed code, tests, and schemas, preserve required copyright notices, license text, NOTICE material, and markers for modified files. Record the original path and SHA.

The project owner approved Apache-2.0 for the SDK on 2026-12-13. `LICENSE` and `NOTICE` carry it. Check dependency compatibility before adding a dependency, and reproduce or extend `NOTICE` whenever a new upstream license or NOTICE material enters the repository. Identify the SDK as unofficial in the README and do not imply official endorsement.

## Final acceptance

Verify every requirement below against the same release candidate. Report unmet requirements as incomplete. Record the release review in the [publication checklist](../progress/07-release.md) rather than changing this reference.

| Area | Required evidence |
| --- | --- |
| Upstream pin | Recorded Core release, App commit, schema SHA, and real Core binary provenance. |
| Build independence | The Kotlin SDK builds independently without UI or Rust runtime dependencies. |
| Typed RPC | Every official method has a public typed binding. All parameters and results have contract tests. Every RPC passes the required real-server behavior tests. |
| Wire behavior | Tests pass for plain and framed modes, applicable frames, events, capabilities, channels, flow control, and file transfer. |
| Official tests | The inventory is complete. Every applicable port or equivalent test passes. Each exclusion has an individual rationale and leaves no SDK coverage gap. |
| Supported environments | Tests pass for JVM local process and SSH connections, and for SDK execution on Android. |
| Reliability | Tests pass for timeouts, disconnection, cancellation, invalid input, concurrency, and resource cleanup. |
| Security | SSH host keys are verified, credentials are protected, and test environments are isolated. |
| Development evidence | Every functional change has tests and recorded Red and Green results. |
| CI | All required jobs pass. No mandatory case is unrun, failed, skipped, or an unsupported stub. |
| Reports | Schema and protocol coverage reports, the official test inventory, and the compatibility table are available. |
| Documentation | The README, KDoc, samples, license files, and changelog are complete. |
| Artifacts | Distributable artifacts work in a separate consumer project. |
| Upstream updates | Upstream change detection, regeneration, and regression checks work. |
