# Official test inventory report

This report joins the audited inventory to the existing reviewed evidence ledger and Gradle JUnit results. It is a gap report, not a release gate or proof of complete coverage. It does not establish XML freshness or binary provenance.

From the repository root, with JDK 17:

```sh
TMPDIR=/tmp python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon --rerun-tasks
python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest
python3 scripts/conformance/official_report.py --inventory docs/inventory/official-tests.tsv --results build/test-results/jvmCoreTest > official-report.json
python3 -m unittest discover -s scripts/conformance -v
```

Retain the pinned-Core run log and report together. The reporter checks the inventory bytes against SHA-256 `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e`. `--mapping` selects a ledger; its default is `scripts/conformance/official-evidence.json`. Exit 0 means every case passed or was reviewed as excluded. Exit 1 means gaps or non-passing evidence remain. Exit 2 means invalid input, including an inventory digest mismatch. Passing tests do not turn partial evidence into full evidence; absent mapped tests are missing.

The reporter and its focused tests originate from unmerged commit `07f6910a`, adapted to the audited inventory on main. No inventory or ledger coverage is promoted here. [PR #28](https://github.com/yDog-1/herdr-kt/pull/28) contains the broader inventory and coverage work. This report does not merge that work or replace release checks.
