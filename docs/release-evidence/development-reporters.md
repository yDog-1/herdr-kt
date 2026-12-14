# Development evidence: conformance reporters

This is a bounded retrospective audit, not a release acceptance result. It covers two assertions in commit `4e0988038108836e4e5aa1b4f7767ae51ecb12b2`, whose parent is `4b085a3d978a15975610da267974837b002c0074`. The release candidate used for this audit is `c618bd397c865fbbbb041ac12339c4146de69fc0`. The comparisons do not cover the rest of the commit or the release's other functional changes.

Both comparisons use the accepted commit's tests and all other accepted files. Each switches only the named implementation file between the parent and the accepted commit. The results are retrospective. They do not establish that development followed test-first ordering or recover the original Red output.

## Wire report identity

`scripts/conformance/test_wire_report.py` contains `WireReportTest.test_rejects_whitespace_test_identity`. It supplies a JUnit test case with a whitespace-only class name. The accepted test expects the report command to reject the identity with exit code 2.

With the parent version of `scripts/conformance/wire_report.py`, the test exited 1 with `AssertionError: 2 != 1`. With the accepted version, the test exited 0 and one test passed. This proves the comparison for that input, not completeness of wire evidence or the other validations in the reporter.

## RPC report errors

`scripts/conformance/test_report.py` contains `ReportTest.test_rejects_false_green_xml`. It checks malformed or contradictory JUnit results. The accepted test expects an error object in the report command's standard output, in addition to an error exit and diagnostic.

With the parent version of `scripts/conformance/report.py`, the test exited 1 with seven `JSONDecodeError: Expecting value` errors because the command's standard output was empty. With the accepted version, the test exited 0 and one test passed. The comparison establishes the error-output behavior. It does not show that the parent accepted malformed results as passing.

## Reproduce

Run this from a clean clone containing both commits, with Python 3, Git, and tar available. This audit used Python 3.14.10. The command creates and removes a temporary archive directory. It does not change the checkout. It checks the exit status and the expected failure text for each Red run, then checks that each Green run passes one test.

```sh
set -eu
repo=$(git rev-parse --show-toplevel)
child=4e0988038108836e4e5aa1b4f7767ae51ecb12b2
parent=4b085a3d978a15975610da267974837b002c0074
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
git -C "$repo" archive "$child" | tar -x -C "$d"

compare() {
    file=$1
    test=$2
    expected=$3
    git -C "$repo" show "$parent:scripts/conformance/$file" > "$d/scripts/conformance/$file"
    if (cd "$d/scripts/conformance" && python3 -m unittest "$test") > "$d/red.log" 2>&1; then
        echo "Unexpected Red pass: $test" >&2
        exit 1
    else
        status=$?
    fi
    test "$status" -eq 1
    grep -F "$expected" "$d/red.log"
    grep -F 'Ran 1 test' "$d/red.log"
    git -C "$repo" show "$child:scripts/conformance/$file" > "$d/scripts/conformance/$file"
    (cd "$d/scripts/conformance" && python3 -m unittest "$test") > "$d/green.log" 2>&1
    grep -F 'Ran 1 test' "$d/green.log"
    grep -Fx 'OK' "$d/green.log"
}

compare wire_report.py test_wire_report.WireReportTest.test_rejects_whitespace_test_identity 'AssertionError: 2 != 1'
compare report.py test_report.ReportTest.test_rejects_false_green_xml 'JSONDecodeError: Expecting value'
```

A missing dependency, import error, or test discovery error is not Red evidence. The command must find the specified failure text and a single executed test for each Red run. The command verifies neither CI nor other release requirements.
