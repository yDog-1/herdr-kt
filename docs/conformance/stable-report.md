# Stable candidate reporting

The aggregates carry forward the reporting logic from [PR #28](https://github.com/yDog-1/herdr-kt/pull/28) using the current inventory, evidence ledgers, and mandatory JVM Core test list. [Issue #32](https://github.com/yDog-1/herdr-kt/issues/32) tracks the remaining evidence. The separate [Release verification workflow](../../.github/workflows/release-verification.yml) runs these checks without starting a release, changing ordinary CI, or establishing 1.0 acceptance.

## Run hosted verification

After GitHub registers **Release verification** on the default branch, select a trusted candidate branch containing this workflow. Review the candidate code and workflow before dispatching. In **Actions → Release verification → Run workflow**, select that branch and supply the candidate's full 40-character lowercase commit SHA as `expected_sha`. The input must match the dispatch event SHA and the actual checkout. If the branch moves before dispatch, a stale input is rejected. Subsequent jobs check out the verified SHA, not the branch tip.

Record the run URL, run attempt, and exact SHA. `release-evidence-<sha>-<attempt>` holds the job summary for that run attempt; `conformance-evidence-<sha>-<attempt>` retains the JSON reports and available fresh JVM Core XML. The conformance artifact can be retained when the JVM job fails, so its presence alone is not a pass. Inspect `summary.json` for invalid inputs versus incomplete coverage, and the run log for JVM test and binary provenance. The separate distribution and Android jobs exercise only local Maven consumers and disposable test fixtures. This workflow does not create tags, publish packages, or authorize promotion.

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

`python3 scripts/release/stable_report.py` summarizes trusted workflow `needs` JSON in `RELEASE_NEEDS` for the full candidate `GITHUB_SHA`. Each required job must report `success` and an `outputs.sha` equal to the candidate. Manual verification also requires `outputs.attempt` to match `GITHUB_RUN_ATTEMPT`. A partial rerun cannot credit job evidence from an earlier attempt. Use **Re-run all jobs** when you need fresh evidence for every job. The workflow requires both the mandatory XML gate and the conformance aggregate to succeed before `jvm_core` can pass. A failed, skipped, missing, or mismatched job is incomplete; malformed job metadata or an invalid dispatch/checkout SHA is not accepted. The job summary also retains the open acceptance blockers from PR #28, so passing jobs alone cannot establish stable acceptance. Ordinary CI and publication do not call the summary.

Run the aggregate fixtures with:

```sh
python3 -m unittest discover -s scripts/conformance
python3 -m unittest discover -s scripts/release/tests -p 'test_conformance_reports.py'
python3 -m unittest discover -s scripts/release/tests -p 'test_stable_report.py'
python3 -m unittest discover -s scripts/release/tests -p 'test_release_verification.py'
actionlint
gh actions-lock --verify
```

## Reconciliation with PR #28

The remaining workflow uses the reports and negative fixtures already ported by PR #256, the current mandatory JVM Core identities, and the existing SSH, distribution, and Android scripts. The old push trigger, `release-check/**` branch bootstrap, and proposed ruleset are intentionally not ported. Neither are the old Kotlin test additions, old ledgers or inventory changes, or the ordinary CI edits. Current tests already include typed terminal operation, raw original-match edit, and named document filter evidence; that does not make the old and current test assertions equivalent. No coverage is credited for assertions only in the old PR.

On the current baseline, the fresh pinned Core suite and mandatory gate passed. The aggregate correctly returned `incomplete`: 29 of 36 RPC methods and 5 of 20 wire obligations had partial evidence; 55 official cases were partial and 357 were unmapped. Hosted dispatch, its runner and emulator setup, and stable acceptance have not been verified.
