# Phase 0. Build and isolation

Requires a selected upstream target. Read the [architecture](../spec/architecture.md), [CI requirements](../spec/ci.md), and [test isolation rules](../spec/security.md).

- [ ] **BUILD-01** Record dependency versions, the JVM target, Android minSdk, and the package name. Record the project owner's decisions on the group ID and publication destination.
- [ ] **BUILD-02** Set up the Gradle Wrapper, the initial modules, and basic CI. Show that a clean checkout builds without Nix and that the baseline CI passes.

  Development tooling is configured in [flake.nix](../../flake.nix) and
  documented in the [README](../../README.md). The SDK modules and CI are pending.

  On x86-64 Linux, `nix flake check` and `pre-commit run --all-files` passed.
  Before this change, the checkout had no flake or wrapper. Outside the Nix
  shell, a temporary Kotlin project using this Gradle configuration compiled
  and ran one JVM test with JDK 17. `check` rejected malformed spacing and a
  generic exception, and `ktlintFormat` fixed the spacing.

  In the Android shell, a temporary Kotlin Multiplatform library built an AAR
  against API 36. The SDK tools created and listed an isolated AVD. This does
  not verify the herdr-kt Android library or device tests.
- [ ] **BUILD-03** Start the pinned Core in an isolated test environment and verify readiness, bounded execution, and cleanup.
