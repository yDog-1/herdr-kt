# Wire evidence report

The report joins the checked-in [wire manifest](../../scripts/conformance/wire-evidence.json) to pinned-Core JVM test results by exact JUnit class and test names. The [wire contract inventory](../inventory/wire-contract.md) explains the underlying S05 obligations. The manifest is not a complete inventory; its mapped rows are not the denominator for wire conformance.

## Run

From a clean checkout of the SDK revision you want to measure, use JDK 17 and Python 3 (available in `nix develop`). Keep the SDK SHA with the fresh XML and report. No other PR checkout or reporter download is needed.

```bash
set -eo pipefail
out=$(mktemp -d)
test -z "$(git status --porcelain)"
git rev-parse HEAD > "$out/sdk-revision"
python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon --rerun-tasks \
  2>&1 | tee "$out/pinned-core.log"
python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest
cp -R build/test-results/jvmCoreTest "$out/junit"
printf 'Evidence directory: %s\n' "$out"
python3 scripts/conformance/wire_report.py --results "$out/junit" > "$out/wire.json"
```

The report uses the repository manifest unless overridden with `--manifest`. It writes JSON to stdout and exits:

- `0` if there are no inventory blockers and every mapped obligation passed in full.
- `1` if there are inventory blockers or any obligations are partial, incomplete, or unmapped. A passing partial assertion does not make an obligation full. Failed, missing, and skipped assertions make the obligation incomplete and remain distinguishable in each evidence entry.
- `2` for invalid input, such as malformed XML or mismatched JUnit counts. The JSON contains an `error` rather than an evidence report.

The strict JVM gate checks mandatory test execution; the wire report answers a separate coverage question. A green gate does not make an incomplete wire inventory pass. The [#233 baseline](baseline-233.md) and reports from PR #28 are historical, not evidence for the current checkout.

Run the reporter's CLI tests with `python3 -m unittest discover -s scripts/conformance -p test_wire_report.py`.
