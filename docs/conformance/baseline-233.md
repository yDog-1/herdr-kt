# Pinned-Core conformance baseline for #233

This is the starting point and follow-up backlog for [#32](https://github.com/yDog-1/herdr-kt/issues/32), not a release verdict. The baseline is SDK [`dab40e972daf5a3d59e9bcb11fb25abd8777141a`](https://github.com/yDog-1/herdr-kt/commit/dab40e972daf5a3d59e9bcb11fb25abd8777141a) on `main`, with the checksum-verified Core v0.1.23 binary at [`d21484342a1431b018f41e753b328ad049983649`](https://github.com/herdrdev/herdr-core/tree/d21484342a1431b018f41e753b328ad049983649). All three reports read the same fresh passing JUnit XML from that SDK revision after the strict gate passed.

| Evidence | Total | Passed / full | Partial | Unmapped | Reviewed exclusions | Failed | Missing | Skipped |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Pinned-Core JVM tests (244 required) | 246 | 246 | — | — | — | 0 | 0 | 0 |
| RPC methods | 36 | 7 | 29 | 0 | — | 0 | 0 | 0 |
| Mapped wire obligations | 15 | 13 | 2 | 0 | — | 0 | 0 | 0 |
| Official inventory cases | 702 | 31 | 54 | 358 | 259 | 0 | 0 | 0 |

The RPC ledger has 180 passing mapped assertions; the wire ledger has 19. Failed, missing, and skipped columns cover mapped evidence, not unlisted wire obligations. The wire reporter flags the overall inventory and each category (frames, events, capabilities, streams) as incomplete, so 15 is not the wire contract denominator. All three reporters returned `1` for gaps, not `2` for invalid input. Passing XML and reviewed exclusions do not turn partial or unmapped evidence into a pass.

[Hosted CI for the baseline SHA](https://github.com/yDog-1/herdr-kt/actions/runs/52426220911) passed `build`, `jvm-core`, `ssh-e2e`, and `android-ssh`. Locally, the first attempt selected JDK 21 and Gradle could not locate its required JDK 17 toolchain; selecting the installed JDK 17 fixed the run. An initial local `check` also lacked PyYAML; the repository's Nix shell supplies it. The wire reporter was not on `main` at the baseline revision; as in the [wire inventory notes](../inventory/wire-contract.md#local-reconnect), this run used only the two unchanged reporter files from [`07f6910a82fdcc70339d5f147a33f33d94d52cb3`](https://github.com/yDog-1/herdr-kt/commit/07f6910a82fdcc70339d5f147a33f33d94d52cb3), with the baseline's wire manifest. No PR #28 reports, test results, or manifests were used.

## Reproduce the historical baseline

For current revisions that include the reporter, use the [in-tree wire report](wire-report.md). The instructions below reproduce the original #233 baseline.

Run from the repository root at the clean baseline revision, with JDK 17 and Python 3 (the repository's `nix develop` shell supplies the build dependencies). Keep the revision, run log, XML, and reports together. In Bash:

```sh
set -eo pipefail
out=$(mktemp -d)
git rev-parse HEAD > "$out/sdk-revision"
test -z "$(git status --porcelain)"
python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon --rerun-tasks \
  2>&1 | tee "$out/pinned-core.log"
python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest
cp -R build/test-results/jvmCoreTest "$out/junit"

wire_rev=07f6910a82fdcc70339d5f147a33f33d94d52cb3
# Fetch only the pinned reporter commit, without changing the SDK checkout.
git init -q "$out/wire-source"
git -C "$out/wire-source" fetch --no-tags --depth=1 https://github.com/yDog-1/herdr-kt.git "$wire_rev"
test "$(git -C "$out/wire-source" rev-parse 'FETCH_HEAD^{commit}')" = "$wire_rev"
git -C "$out/wire-source" show "$wire_rev:scripts/conformance/wire_report.py" > "$out/wire_report.py"
git -C "$out/wire-source" show "$wire_rev:scripts/conformance/junit.py" > "$out/junit.py"
python3 scripts/conformance/report.py --results "$out/junit" > "$out/rpc.json" || test "$?" -eq 1
python3 "$out/wire_report.py" --manifest scripts/conformance/wire-evidence.json \
  --results "$out/junit" > "$out/wire.json" || test "$?" -eq 1
python3 scripts/conformance/official_report.py --inventory docs/inventory/official-tests.tsv \
  --results "$out/junit" > "$out/official.json" || test "$?" -eq 1
printf '%s\n' "$out"
```

See the [RPC ledger](report-blocker.md#run), [wire inventory](../inventory/wire-contract.md), and [official report](official-report.md) for input and status definitions.

## This slice: typed `file.read` in plain mode

Pinned [`files.rs`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/files.rs#L8-L17) lets Core return up to 8 MiB of line content. The SDK's default [`JsonLineLimits`](../../src/commonMain/kotlin/jp/ydog/herdr/kt/protocol/JsonLineCodec.kt) allows a 1 MiB JSON line. The test `PinnedCoreFileReadSdkInteropTest.plainReadPagesFitButWholeReplyExceedsDefaultLineLimit` uses two distinct 600,000-character ASCII lines. Two one-line requests return the exact text and line counts. An uncapped read of the same file reports `RpcOutcomeUnknownException` for `file.read`, with a `JsonLineException` in the cause chain, not a Core RPC error. The next call is rejected on the closed session before it can be sent. On a separate plain session with a 2 MiB JSON line limit, the identical uncapped request returns both lines verbatim with start line 1, end line 2, and total lines 2. The control distinguishes the default limit from a malformed reply without relying on exception wording. This test covers the default plain-mode boundary, not the exact byte edge of the codec or the framed limit. `file.read` stays partial; neither the wire nor official mapping is promoted.

As a negative control, run the updated strict gate against the retained, passing baseline XML: it exits `1` naming only the new test identity. The same gate must pass on fresh XML from the updated revision.

## Priorities for #32

1. Make the wire gap report runnable on `main`, then audit the missing S05 entries by direction and category. Prioritize stream teardown, credit and capability fallback where missing coverage affects live SDK clients.
2. Review callable bindings and request/result contracts independently, then close the highest-impact partial RPC outcomes (start with reconnect/restart and transfer failures). Track unverified modes and environments separately from passing paths.
3. Triage the unmapped and partial official cases by assertion, starting with protocol-facing Core and App cases that can share deterministic JVM fixtures. Keep reviewed exclusions separate and require real environment results for platform-specific paths.
