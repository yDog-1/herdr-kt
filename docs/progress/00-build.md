# Phase 0. Build and isolation

Requires a selected upstream target. Read the [architecture](../spec/architecture.md), [CI requirements](../spec/ci.md), and [test isolation rules](../spec/security.md).

- [ ] **BUILD-01** Record dependency versions, the JVM target, Android minSdk, and the package name. Record the project owner's decisions on the group ID and publication destination.
- [ ] **BUILD-02** Set up the Gradle Wrapper, the initial modules, and basic CI. Show that a clean checkout builds without Nix and that the baseline CI passes.
- [ ] **BUILD-03** Start the pinned Core in an isolated test environment and verify readiness, bounded execution, and cleanup.
