# Official test inventory

Pinned sources: Herdr-core `d21484342a1431b018f41e753b328ad049983649`; Herdr App `4e6c8b3b3a146925aeae9069d4c06d328c2c44a1`. Their pin details are in [`../../upstream.lock`](../../upstream.lock). `official-tests.tsv` contains one row per individually named Rust `#[test]`/`#[tokio::test]` discovered in Core crate tests and inline `src` tests, plus App `src/hc.rs`. Each row carries the source path and file SHA-256, test ID, effective cfg (including file-level, inline-module, and external-module gates), ignored marker, class and per-test action/exclusion rationale, Kotlin mapping, and current status. It is an inventory, not evidence that SDK equivalents already pass.

## Reproduce extraction

Check out the exact pinned revisions, then run from repository root:

```sh
git clone https://github.com/herdrdev/herdr-core.git /tmp/herdr-core-inventory
git -C /tmp/herdr-core-inventory checkout d21484342a1431b018f41e753b328ad049983649
git clone https://github.com/herdrdev/herdr-app.git /tmp/herdr-app-inventory
git -C /tmp/herdr-app-inventory checkout 4e6c8b3b3a146925aeae9069d4c06d328c2c44a1
python3 docs/inventory/generate.py \
  --core /tmp/herdr-core-inventory \
  --app /tmp/herdr-app-inventory \
  --output docs/inventory/official-tests.tsv
```

The generator discovers named synchronous or asynchronous test functions decorated with Rust `#[test]` or `#[tokio::test]` (including argument-bearing Tokio test attributes) in all Core crate test and source files and App's `src/hc.rs`. It records the whole containing file SHA-256, function attributes (`cfg` and `ignore`), file-level inner `cfg` attributes, and `cfg` attributes on external-module declarations and detected enclosing inline modules. It does not attempt to compile or run tests. Discovery is regex-based rather than a Rust parser: macro-generated tests, `cfg_attr`-generated tests, and test functions whose syntax does not match the supported attribute/function pattern can be missed. Inline-module cfg scope uses brace-depth scanning and may misidentify scope if braces in comments or literals are encountered before the target test. A regression test for async/parameterized Tokio test discovery and inline-module cfg recording is in `test_generate.py`. Files with no tests are absent. Core test support files are scanned too, but only test-decorated functions produce rows. Re-run after a source pin change and review classification/reason changes.

## Classification

- **A** means port as an SDK-facing test of the same behavior.
- **B** means add a black-box SDK test for the public contract; Core server tests do not themselves exercise the Kotlin SDK.
- **C** means server internals, OS/process/CLI/distribution behavior, or App/UI implementation outside SDK responsibility. `exclusion_or_action_reason` is recorded per test, never inferred as a group-level exemption.

Read current row and class counts from the generated `official-tests.tsv`; do not duplicate them here. Counts describe this syntax-based extraction, not a proof of complete Rust test discovery. `C-unreviewed` is explicitly not an approved exclusion; each row needs assertion-level review. Individually audited Core decisions are exact test-ID overrides in `generate.py`, each bound to the full containing-file SHA-256; the 13 App decisions for `src/hc.rs` are bound to that file's pinned SHA-256. Regeneration preserves a decision only while its source hash matches; any source change falls back to `C-unreviewed` and requires another assertion-level review. Fixture regression tests verify that stale Core and App decisions are dropped after source changes. For the reviewed Ghostty tests, B means only that a specific result has a public SDK equivalent; private replay bytes, replay-specific colors and title resets, VT modes, grapheme/parser implementation details, and the 64 KiB continuation threshold are not themselves public contracts. The App/CI source audit is in [`app-ci-audit.md`](app-ci-audit.md). Seven tests in pinned Core `crates/herdr-core/src/picker.rs` are individually SHA-bound `C-reviewed` exclusions because they assert Core CLI picker formatting, key parsing, filtering, and search behavior, outside SDK responsibility. A/B assertions remain unverified until a Kotlin test ID and a passing SDK result are recorded. Ignored Rust tests remain listed with their exact ignore reason; they are not treated as passing. The intentionally ignored App integration test requires an isolated `HC_SESSION=test-*`, `XDG_STATE_HOME`, and running `hc`; that environment is not invoked by extraction.

## Partial SDK evidence

### Plain and framed sessions

At Core `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/m0.rs` has SHA-256 `823aac74e7c69ba119c97a2585dc4f58ea7fe2ccf32caf9e435af1cbe957df86`. The following mappings are partial. They do not claim that the upstream Rust tests ran.

| Pinned Core test | Passing Kotlin SDK test | Assertion coverage and limits |
| --- | --- | --- |
| `plain_mode_speaks_json_rpc_lines` | `HerdrSessionCoreInteropTest.discoversThePinnedCoreOverPlainMode` | `HerdrSession` connects in plain mode, observes `framed: false`, and receives `rpc.discover` equal to the pinned schema. The advertised method list equals the discovered list. Generation, ID length, individual error codes and kinds, and malformed JSON remain unverified by this test. It does not assert the raw reply ID. |
| `hello_switches_to_framed_mode` | `HerdrSessionCoreInteropTest.negotiatesAndCallsThePinnedCoreOverFramedMode` | `HerdrSession` connects with framed mode requested, then obtains `terminal.list` arrays and the pinned `rpc.discover` schema. This exercises the SDK switch and framed RPC. It does not independently assert the hello `framed` value, raw frame channel and kind, reply ID, or the upstream `server.status` PID assertion. |

On Linux x86-64, run the selected tests against the checksum-verified pinned binary with JDK 17. The lifecycle runner isolates and stops Core.

```sh
python3 scripts/build-03/lifecycle.py --command-timeout 240 --workload-command "$(command -v bash)" -c '
  export JAVA_HOME="$1"
  ./gradlew --no-daemon jvmTest \
    --tests jp.ydog.herdr.kt.session.HerdrSessionCoreInteropTest.discoversThePinnedCoreOverPlainMode \
    --tests jp.ydog.herdr.kt.session.HerdrSessionCoreInteropTest.negotiatesAndCallsThePinnedCoreOverFramedMode
' bash "$JAVA_HOME"
```

Check `build/test-results/jvmTest/TEST-jp.ydog.herdr.kt.session.HerdrSessionCoreInteropTest.xml` for both test names and zero failures, errors, and skips.

### Document-only subscription

`PinnedCoreEventsContractTest.namingDocumentsAsksForDocumentsAlone` uses typed subscriptions against a live terminal to check document-only, combined, terminal-only, and default filters. Ordered document and label events provide positive controls for exclusions. `typedDocumentSubscriberHearsExactNamesAndPrefixes` checks the pinned exact-name and prefix cases. These SDK tests do not run the upstream Rust tests.

Run the existing SDK test against the official pinned binary through the isolated lifecycle runner. The runner downloads and verifies the archive specified in `upstream.lock`, creates private Core state, and stops Core after the workload. On Linux x86-64 with Python 3.10 or later, set `JAVA_HOME` to JDK 17 and run from the repository root. Gradle downloads its dependencies into the isolated Gradle home.

```sh
python3 scripts/build-03/lifecycle.py --command-timeout 240 --workload-command "$(command -v bash)" -c '
  export JAVA_HOME="$1"
  ./gradlew --no-daemon jvmTest --tests jp.ydog.herdr.kt.session.EventsCoreInteropTest.documentSubscriptionHasAnEmptySnapshotAndHearsDocumentChanges
' bash "$JAVA_HOME"
```

Check the Gradle test report to confirm that the selected test ran and was not skipped. Run `python3 -m unittest docs.inventory.test_generate.GenerateInventoryTests.test_document_only_sdk_mapping_is_source_bound` to verify that a changed upstream source drops the mapping.

### Typed file read

For `Core:crates/herdr-core/src/files.rs::reads_give_whole_lines_from_an_offset_within_a_byte_cap` at Core `d21484342a1431b018f41e753b328ad049983649`, the following required tests use generated `FileReadRpc` against the pinned binary. Both are required by `scripts/build-03/jvm_core_required.tsv`.

| Pinned assertion in `files.rs` | Typed witness |
| --- | --- |
| Lines 208–209: offset 2, limit 2 returns `2\n3\n`, first 2, last 3, and 4 total lines. | `PinnedCoreFileReadSdkInteropTest.readsLinesAndRejectsInvalidRanges` checks the same result. |
| Lines 210–211: the cap cuts before the next whole line. | The same test checks a cutoff between multibyte UTF-8 lines and all metadata. |
| Lines 212–213: JSON-escaped control bytes make the next line exceed the cap. | `PinnedCoreTypedFileReadParityTest.escapedControlLineAfterShortLineIsCutAtTheRealCap` checks that the short line is returned alone, then reads the control line at offset 2. |
| Line 214: an oversized control-character line returns `invalid_params`. | `readsLinesAndRejectsInvalidRanges` checks the RPC error code and kind. |
| Lines 215–216: an empty file returns empty text, first 1, last 0, and 0 lines. | `readsLinesAndRejectsInvalidRanges` checks the same result. |
| Line 217: a past-end offset returns `invalid_params`. | `readsLinesAndRejectsInvalidRanges` checks a past-end offset, its RPC error code, and kind. |

The RPC uses Core's fixed 8 MiB cap. The unit test's injected 9- and 15-byte caps are not RPC parameters, so the typed witnesses use larger inputs rather than identical byte counts. Both tests configure a 9 MiB JSONL limit because the SDK default is 1 MiB. This audit covers the listed official case, not every `file.read` behavior. Broader RPC coverage remains partial. Run the full pinned suite and XML gate using the commands below.

This case is mapped in `scripts/conformance/official-evidence.json`; the mapping does not promote broader `file.read` coverage. The PR #28 release reporter at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` rejects the unchanged inventory with `inventory SHA-256 mismatch`: it expects `0473c26cb5b04a0ad120f7734b9b69160161b5d49a93ff99639dcdc67077ebe3`, not the current `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e`. A diagnostic call to its `report` function with the current digest and only `build/test-results/jvmCoreTest` reports the mapped case as passed when both required witnesses pass. This diagnostic does not replace the stock reporter's pin check.

### Local run and exec results

These SDK tests passed on Linux against the checksum-verified official Core at
`d21484342a1431b018f41e753b328ad049983649`. Both use `HerdrSession.connect`
and generated RPC bindings in `PinnedCoreRunExecSdkInteropTest`.

| Pinned Core case | Required SDK test | Verified and open assertions |
| --- | --- | --- |
| `crates/herdr-core/tests/run.rs::a_quick_command_returns_its_output_and_exit_code_and_leaves_no_note` | `waitedRunReturnsOutputAndExitCode` | `terminal.run` returns `hi` and an ended wait with exit code 3. The absence of a parent notification and the shell-line case remain unverified. |
| `crates/herdr-core/tests/exec.rs::exec_feeds_what_is_piped_with_stdin_flag_and_nothing_without` | `execEchoesBinaryStdinAndClosesOmittedStdin` | Local `machine.exec` echoes 300,000 binary bytes. With input omitted, the child sees EOF. Remote execution and CLI flag handling are not covered. |

Run the tests and validate their reports from the repository root:

```sh
python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon
python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest
```

## Scope and evidence

The Core source scan includes every `crates/*/tests/**/*.rs` and `crates/*/src/**/*.rs` test function. App scope includes its complete pinned `src/hc.rs` tests; other App tests are not SDK protocol tests unless a source audit finds communication assertions outside this module. Core CI source is `.github/workflows/ci.yml`; the release workflow is `.github/workflows/release.yml`. The CI test job runs `cargo test --locked --no-fail-fast --target <matrix target> <optional filter> -- --test-threads <matrix threads>`. Review workflow matrix and test commands when establishing upstream baseline runs. Do not confuse running upstream Rust tests with exercising Kotlin SDK.

The separate [`wire-contract.md`](wire-contract.md) inventories frames, events, capabilities and stream transitions, as required by conformance policy. Its mappings are explicitly pending until Kotlin verification is implemented.
