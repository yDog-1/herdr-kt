# Stable candidate reporting

The aggregates carry forward the reporting logic from [PR #28](https://github.com/yDog-1/herdr-kt/pull/28) using the current inventory, evidence ledgers, and mandatory JVM Core test list. They do not start a release, change the ordinary CI gates, or establish 1.0 acceptance. [Issue #32](https://github.com/yDog-1/herdr-kt/issues/32) tracks the remaining evidence. PR #28's separate release-verification workflow and candidate-SHA guard were not ported; they remain unreviewed scope for a follow-up, not a workflow readiness claim.

## Pinned Core evidence

From a clean checkout of the exact candidate, record `git rev-parse HEAD` and the verification log. Use the disposable fixture runner with the checked-in Core pin:

```sh
python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon --rerun-tasks
python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest
python3 scripts/release/conformance_reports.py
```

The aggregate writes `rpc.json`, `wire.json`, `official.json`, and `summary.json` under `build/release-conformance/`. Keep them together with the exact candidate SHA and fresh JUnit XML; the reports do not authenticate the origin of a supplied XML directory. `--results` can point to a copy for negative controls. The aggregate does not replace the ordinary JVM Core gate. The distinction is:

- **0 / `passed`:** all mandatory JVM cases passed, RPC and wire coverage is full, and every official case passed or has an individually reviewed exclusion.
- **1 / `incomplete`:** evidence is absent, partial, unmapped, skipped, or failed, or the wire inventory is incomplete. A passing mandatory JVM gate alone is not full coverage.
- **2 / `invalid`:** malformed input (including duplicate JSON keys in evidence mappings) or a provenance mismatch (including an official inventory digest mismatch). A valid report can still be emitted for an unaffected evidence ledger.

## Candidate job summary

`python3 scripts/release/stable_report.py` summarizes trusted workflow `needs` JSON in `RELEASE_NEEDS` for the full candidate `GITHUB_SHA`. Each required job must report `success` and an `outputs.sha` equal to the candidate. A future caller must require both the mandatory XML gate and the conformance aggregate to succeed before marking `jvm_core` successful. The job summary also retains the open acceptance blockers from PR #28, so passing jobs alone cannot establish stable acceptance. The command is standalone; it is not wired into CI or publication.

Run the aggregate fixtures with:

```sh
python3 -m unittest discover -s scripts/conformance
python3 -m unittest discover -s scripts/release/tests -p 'test_conformance_reports.py'
python3 -m unittest discover -s scripts/release/tests -p 'test_stable_report.py'
```
