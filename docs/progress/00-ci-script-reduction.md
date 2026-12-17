# CI script reduction

This work follows [BUILD-02](00-build.md) and preserves the test and notification behavior described in [RELEASE-03](07-release.md).

- [x] Use GitHub's `actions/setup-python` for the CI build and upstream fixture and detection jobs. The jobs share the Python version and PyYAML requirement in `.github/`. The setup action does not install project dependencies, so each job retains a `pip install` step.
  - `actions/setup-python` [v7.1.0](https://github.com/actions/setup-python/releases/tag/v7.1.0), published October 22, 2026, resolves to `6d4fd22b20465ccc0f7354476588e8df7c9ca0e0`. Run `gh actions-lock --no-narrow` to keep the full SHA in the workflows, then `gh actions-lock --verify` and `gh actions-lock --verify-local`. Both verification modes passed for all five workflows. The tool warns that it prefers a tagged reference.
  - The local checks used the tool-cache distribution for Python 3.10.22 on Ubuntu 22.04 x64, with its loader adjusted for the local NixOS host, and PyYAML 6.0.4. `./gradlew check --offline --no-daemon`, 53 upstream tests, 88 inventory tests, and the lifecycle and report gate fixtures passed. The upstream fixtures include the read-only report handoff and notification guards.
- [x] Remove the standalone schema checksum shell step. Gradle `check` already depends on `verifyRpcContracts`. In a disposable checkout, `./gradlew verifyRpcContracts` passed for the committed schema and failed after appending a newline, reporting that its SHA-256 did not match `upstream.lock`. The schema is pinned to Core `v0.1.23`, commit `d21484342a1431b018f41e753b328ad049983649`.
- [ ] Run the changed workflows on GitHub-hosted runners. Local verification did not run the hosted jobs, real Core and SSH suites, Android fixtures, or publishing.
