# Development evidence: contradictory RPC test results

This retrospective audit covers one false-green behavior in the RPC conformance reporter. It is not release acceptance evidence for the complete reporter or other changes. The landed squash is `cfd2f22a8b78fde3743d908a8a4806c32096d85e` from PR #22. Its first parent has no reporter, so the comparison uses the retained development commits instead.

The development commit `cc5966a7766ccafff52eaf045e7b61d3cbb9d620` introduced the reporter. Its child `0d13fb55061ed56aa908c39d291917a8387b9ef6` added `scripts.conformance.test_report.ReportTest.test_rejects_false_green_xml`. The next commit, `360ea6e2a2c4ac6d5b46c8f5a298bdbce24eb273`, fixed the reporter. The fix commit and the landed squash have identical `scripts/conformance/report.py` files.

The test includes a suite declaring one failure while its only testcase has no failure element. This input is contradictory. The reporter must reject it instead of counting the mapped method as passed. The test uses a synthetic one-method schema and mapping. The pinned Core revision is `d21484342a1431b018f41e753b328ad049983649`; the archived `schema/hc.openrpc.json` has SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`. The synthetic input tests report validation, not Core interoperability or the coverage of the real mapping.

With Python 3.14.10, the test commit's reporter returned exit 0 for the contradictory-count fixture and put `hello` in `passed`. The added test failed with `AssertionError: 2 != 0` for that fixture and three other false-green fixtures. The same test passed with the fixed reporter and with the landed squash reporter. In a separate direct invocation, the fixed reporter returned exit 2 with `invalid testsuite failures count`, while both reporters accepted the consistent control suite with exit 0.

The commit ancestry places the test before the fix. These are retrospective executions, not recovered logs from the original development run, and do not prove when the original test was executed.

## Reproduce

Run from a clone containing the three retained development objects and the squash object. A squash merge does not guarantee that the development objects remain reachable in every clone. The comparison requires Git, tar, and Python 3. It creates a private temporary directory, retains the raw logs there, and prints its location.

```sh
set -eu
umask 077
repo=$(git rev-parse --show-toplevel)
test_commit=0d13fb55061ed56aa908c39d291917a8387b9ef6
fix=360ea6e2a2c4ac6d5b46c8f5a298bdbce24eb273
landed=cfd2f22a8b78fde3743d908a8a4806c32096d85e
base=cc5966a7766ccafff52eaf045e7b61d3cbb9d620
test "$(git rev-parse "$test_commit^1")" = "$base"
test "$(git rev-parse "$fix^1")" = "$test_commit"
git diff --exit-code "$fix" "$landed" -- scripts/conformance/report.py
work=$(mktemp -d)
printf 'Raw logs: %s\n' "$work"
git archive "$test_commit" | tar -x -C "$work"
printf '%s  %s\n' bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8 "$work/schema/hc.openrpc.json" | sha256sum -c -

mkdir "$work/input" "$work/input/results"
printf '%s\n' '{"methods":[{"name":"hello"}]}' > "$work/input/schema.json"
printf '%s\n' '[{"method":"hello","class":"Example","test":"works","scope":"full","assertion":"typed result"}]' > "$work/input/mapping.json"
digest=$(sha256sum "$work/input/schema.json" | cut -d ' ' -f 1)
run_report() {
    python3 "$work/scripts/conformance/report.py" --schema "$work/input/schema.json" \
        --schema-sha256 "$digest" --mapping "$work/input/mapping.json" --results "$work/input/results"
}
for rev in "$test_commit" "$fix" "$landed"; do
    git -C "$repo" show "$rev:scripts/conformance/report.py" > "$work/scripts/conformance/report.py"
    if (cd "$work" && python3 -m unittest scripts.conformance.test_report.ReportTest.test_rejects_false_green_xml) > "$work/$rev-test.log" 2>&1; then
        status=0
    else
        status=$?
    fi
    if [ "$rev" = "$test_commit" ]; then
        test "$status" -eq 1
        grep -F "(label='contradictory count')" "$work/$rev-test.log"
        grep -F 'AssertionError: 2 != 0' "$work/$rev-test.log"
    else
        test "$status" -eq 0
        grep -Fx 'OK' "$work/$rev-test.log"
    fi
    grep -F 'Ran 1 test' "$work/$rev-test.log"

    printf '%s\n' '<testsuite tests="1" skipped="0" failures="0" errors="0"><testcase classname="Example" name="works"/></testsuite>' > "$work/input/results/test.xml"
    run_report > "$work/$rev-control.out" 2> "$work/$rev-control.err"
    python3 -c 'import json,sys; assert json.load(open(sys.argv[1]))["passed"] == ["hello"]' "$work/$rev-control.out"

    printf '%s\n' '<testsuite tests="1" skipped="0" failures="1" errors="0"><testcase classname="Example" name="works"/></testsuite>' > "$work/input/results/test.xml"
    if run_report > "$work/$rev-bad.out" 2> "$work/$rev-bad.err"; then status=0; else status=$?; fi
    if [ "$rev" = "$test_commit" ]; then
        test "$status" -eq 0
        python3 -c 'import json,sys; assert json.load(open(sys.argv[1]))["passed"] == ["hello"]' "$work/$rev-bad.out"
    else
        test "$status" -eq 2
        grep -F 'invalid testsuite failures count' "$work/$rev-bad.err"
    fi
done
```

A missing object, test discovery failure, or environment error is not Red evidence. Inspect the retained logs before removing the temporary directory. This comparison does not establish the other reporter validations or original test-first execution.
