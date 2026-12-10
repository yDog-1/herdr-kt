# Phase 0. Build and isolation

Requires a selected upstream target. Read the [architecture](../spec/architecture.md), [CI requirements](../spec/ci.md), and [test isolation rules](../spec/security.md).

- [ ] **BUILD-01** Record dependency versions, the JVM target, Android minSdk, and the package name. Record the project owner's decisions on the group ID and publication destination.
  - The version catalog pins Kotlin Multiplatform 2.4.21, ktlint Gradle 15.0.0, ktlint engine 2.0.0, and Detekt 2.0.0-alpha.7. The Gradle build targets JVM with JDK 17. Android minSdk and the SDK package name are not configured because the Android library and public SDK API are not established. The owner has not chosen the group ID or publication destination; those values remain unset.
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
  - Root cause: the status observer used a different `HC_SESSION`. Pinned Core v0.1.23 uses `HC_SESSION` to select an isolated Core and auto-starts that session on connect, so the observer created a second daemon whose PID could not exit when the runner stopped its original session. The observer now queries status through the started Core's session. See [audit notes](../../.audit/build-03/README.md) and [fixed real run](../../.audit/build-03/pidfd-real-run-fixed.log).
  - TDD regression evidence: [root-cause-red.log](../../.audit/build-03/root-cause-red.log) records `b03o-…` versus `build03-…` before the fix. [current-green.log](../../.audit/build-03/current-green.log) records all 13 fake lifecycle tests passing. The pinned real run reports `server.status PID exited after server stop` and `hc 0.1.23`; see [pidfd-real-run-fixed.log](../../.audit/build-03/pidfd-real-run-fixed.log).
