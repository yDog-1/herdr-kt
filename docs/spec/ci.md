# CI and quality gates

Use the Gradle Wrapper and pin dependency versions. A Nix development environment is optional. Users must be able to build the project without Nix. Choose the Gradle task names during foundation work and document how to run the checks together in the project README.

## Required jobs

| Job | Checks |
| --- | --- |
| Lint and build | Formatting, static analysis, JVM build, and Android build |
| Unit | Unit, generator, codec, concurrency, and regression tests |
| Schema | Upstream SHA checks, schema validation, regeneration diff, and RPC coverage |
| Protocol | Frame, event, and capability conformance, and fault tests |
| Integration | All RPCs and applicable official test ports against the pinned real Core |
| SSH E2E | Core operations and security checks through a dedicated SSH server |
| Android | SDK execution and connection tests on an emulator or equivalent device |
| Report | Test results, coverage, unrun cases, and upstream SHA |
| Release | Artifact generation, licenses, consumer samples, and public API |

## Merge and release

Run relevant required tests and regressions for each feature PR. All mandatory gates must pass before merging into `main`. If heavy checks use separate jobs, run every mandatory gate on the same release-candidate commit.

The report job must fail on failed, missing, skipped, or unrun required cases, including cases with no test environment. Fix or rerun infrastructure failures. Do not count a job that ran no checks as successful. Do not fetch an unpinned latest version on each run. Use least privilege in CI.

Generate the [conformance reports](conformance.md#coverage-and-reporting) and apply the [release acceptance criteria](release.md#final-acceptance).
