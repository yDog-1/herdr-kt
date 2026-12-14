# Phase 0. Build and isolation

Requires a selected upstream target. Read the [architecture](../spec/architecture.md), [CI requirements](../spec/ci.md), and [test isolation rules](../spec/security.md).

- [x] **BUILD-01** Record dependency versions, the JVM target, Android minSdk, and the package name. Record the project owner's decisions on the group ID and publication destination.
  - Recorded: Kotlin Multiplatform 2.4.21, ktlint Gradle 15.0.0, ktlint engine 2.0.0, Detekt 2.0.0-alpha.7, kotlinx-coroutines 1.10.2, kotlinx-serialization-json 1.9.0, JSch 2.28.9 (SSH), Apache MINA SSHD 2.20.1 (SSH test server); JVM toolchain and target JDK 17 (`gradle/libs.versions.toml`, `build.gradle.kts`).
  - Owner decisions (2026-12-13): group ID `jp.ydog.herdr-kt`, artifact `herdr-kt`, version `0.1.0-SNAPSHOT`, recorded as `group`/`version` in `build.gradle.kts`. Publication destination: a local/staging Maven repository only. No external repository is configured and nothing is published; Maven Central would additionally need proof of control over the `jp.ydog` namespace plus signing credentials, so that stays a later decision under BUILD-02 and RELEASE-02.
  - The package follows the owner's instruction to use the same namespace everywhere: a hyphen is legal in a Maven group ID but not in a Java or Kotlin package name, so `jp.ydog.herdr-kt` becomes the package `jp.ydog.herdr.kt`, and the Android namespace matches it. All sources, generated RPC output, Gradle test filters, and scripts were renamed in the same change; no consumer exists yet.
  - Android: minSdk 26 approved, compileSdk 36, namespace `jp.ydog.herdr.kt`. The floor is measured, not guessed: the shared `jvmAndroidMain` sources use `java.nio.file` and `java.util.Base64`, both first available at API 26. The Android target itself is not on `main` yet; it lands with `05-android`, which needs the `.#android` Nix shell.
- [ ] **BUILD-02** Set up the Gradle Wrapper, the initial modules, and basic CI. Show that a clean checkout builds without Nix and that the baseline CI passes.
  - The Gradle Wrapper and root Kotlin Multiplatform JVM project are configured. Added GitHub Actions CI to run `./gradlew check` on pushes and pull requests with Temurin JDK 17. The baseline check passes in the Nix development shell. A run on GitHub Actions is still required before this item can close.

  Development tooling is configured in [flake.nix](../../flake.nix) and
  documented in the [README](../../README.md). The SDK modules and a passing CI run remain pending.

  On x86-64 Linux, `nix flake check` and `pre-commit run --all-files` passed.
  Before this change, the checkout had no flake or wrapper. Outside the Nix
  shell, a temporary Kotlin project using this Gradle configuration compiled
  and ran one JVM test with JDK 17. `check` rejected malformed spacing and a
  generic exception, and `ktlintFormat` fixed the spacing.

  In the Android shell, a temporary Kotlin Multiplatform library built an AAR
  against API 36. The SDK tools created and listed an isolated AVD. This does
  not verify the herdr-kt Android library or device tests.
- [x] **BUILD-03** Start the pinned Core in an isolated test environment and verify readiness, bounded execution, and cleanup.
  - Added [`scripts/build-03/lifecycle.py`](../../scripts/build-03/lifecycle.py), its fake Core, and behavior tests in [`scripts/build-03/test_lifecycle.py`](../../scripts/build-03/test_lifecycle.py). The runner verifies the Linux x86-64 archive hash in `upstream.lock` for Core v0.1.23, commit `d21484342a1431b018f41e753b328ad049983649`.
  - The runner creates a private temporary root, a unique `HC_SESSION`, isolated HOME and XDG paths, and a sanitized PATH. It requires a valid JSON-RPC `hello` reply before running the bounded workload. It resolves curl only in trusted system/Nix directories and disables curl configuration. The public CLI does not accept a test binary. Cleanup uses `server stop` and verifies exit of the exact pidfd-observed daemon.
  - Root cause: the status observer used a different `HC_SESSION`. Pinned Core v0.1.23 uses `HC_SESSION` to select an isolated Core and auto-starts that session on connect, so the observer created a second daemon whose PID could not exit when the runner stopped its original session. The observer now queries status through the started Core's session. See audit notes and fixed real run.
  - TDD regression evidence: root-cause-red.log records `b03o-…` versus `build03-…` before the fix. current-green.log records all 13 fake lifecycle tests passing. The pinned real run reports `server.status PID exited after server stop` and `hc 0.1.23`; see pidfd-real-run-fixed.log.
