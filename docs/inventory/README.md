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

Read current row and class counts from the generated `official-tests.tsv`; do not duplicate them here. Counts describe this syntax-based extraction, not a proof of complete Rust test discovery. `C-unreviewed` is explicitly not an approved exclusion; each row needs assertion-level review. Individually audited Core decisions are exact test-ID overrides in `generate.py`, each bound to the full containing-file SHA-256; the 13 App decisions for `src/hc.rs` are bound to that file's pinned SHA-256. Regeneration preserves a decision only while its source hash matches; any source change falls back to `C-unreviewed` and requires another assertion-level review. Fixture regression tests verify that stale Core and App decisions are dropped after source changes. For the reviewed Ghostty tests, B means only that a specific result has a public SDK equivalent; private replay bytes, replay-specific colors and title resets, VT modes, grapheme/parser implementation details, and the 64 KiB continuation threshold are not themselves public contracts. The App/CI source audit is in [`app-ci-audit.md`](app-ci-audit.md). Seven tests in pinned Core `crates/herdr-core/src/picker.rs` are individually SHA-bound `C-reviewed` exclusions because they assert Core CLI picker formatting, key parsing, filtering, and search behavior, outside SDK responsibility. All A/B cases remain unverified until a Kotlin test ID and a passing SDK result are recorded. Ignored Rust tests remain listed with their exact ignore reason; they are not treated as passing. The intentionally ignored App integration test requires an isolated `HC_SESSION=test-*`, `XDG_STATE_HOME`, and running `hc`; that environment is not invoked by extraction.

## Official-test acceptance report

Run the report after the pinned Core suite. This is a separate release prerequisite from the RPC report and the mandatory JUnit gate.

```sh
python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon
python3 scripts/conformance/official_report.py --inventory docs/inventory/official-tests.tsv --results build/test-results/jvmCoreTest
```

The command emits JSON. Exit 0 means every inventory case is either a reviewed C exclusion or has complete passing A/B evidence. Exit 1 means coverage is incomplete, including missing, skipped, or failed tests. Exit 2 means an input is invalid. The inventory SHA-256 in `official_report.py` pins the complete expected set. When the inventory changes, review the generated inventory and update that pin in the same change. The report does not prove that the regex-based upstream extraction found every Rust test.

`scripts/conformance/official-evidence.json` adds evidence without repeating the expected-case list. Each entry identifies an inventory `test_id` and its `file_sha256`. Use `scope: full` only after reviewing every assertion in that upstream case. List each applicable assertion by description under `assertions`, with its exact JUnit `class` and `test` identities in `tests`. List each excluded assertion and its individual reason under `exclusions`. A `partial` entry cannot pass. A full entry is an auditable reviewer declaration, not a machine proof that the assertion list is complete. Review it against the pinned upstream source and SDK test code. The checker requires every listed JUnit case to pass, but cannot prove what a test asserts. It never uses `upstream_result` or the inventory's Kotlin test title as passing evidence. The mapping records complete and partial cases. Unmapped and partial cases remain open.

A C-reviewed row uses its individual inventory reason. C-unreviewed and unknown classifications remain open. Ignored upstream B cases still require SDK evidence. The report rejects mismatched file hashes, unknown or duplicate mappings, duplicate XML test identities, and inconsistent suite counts. Test results must come from the current pinned run; the XML itself does not establish binary provenance.

At repository baseline `48a5296824407de1f88f58bf89c9ce88d2d3241d`, the pinned Core suite and report commands above produced 259 reviewed exclusions, one partial case, and 442 unmapped cases. The report exited 1. These counts describe inventory rows, not verified assertions. Re-run the commands to obtain the current report.

## SDK evidence for one event filter case

At Core `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/src/events.rs::naming_documents_alone_asks_for_documents_alone` checks four filter combinations. `PinnedCoreEventsContractTest.namingDocumentsAsksForDocumentsAlone` verifies them through typed subscriptions against the pinned binary: document-only receives `app` but not terminal labels, combined receives both, terminal-only receives labels but not `app`, and the default receives both. Ordered broadcasts and positive controls make the exclusions observable without relying on silence. This covers that official case only, not the whole events method or protocol. The upstream Rust test was not run.

Run the existing SDK test against the official pinned binary through the isolated lifecycle runner. The runner downloads and verifies the archive specified in `upstream.lock`, creates private Core state, and stops Core after the workload. On Linux x86-64 with Python 3.10 or later, set `JAVA_HOME` to JDK 17 and run from the repository root. Gradle downloads its dependencies into the isolated Gradle home.

```sh
python3 scripts/build-03/lifecycle.py --command-timeout 240 --workload-command "$(command -v bash)" -c '
  export JAVA_HOME="$1"
  ./gradlew --no-daemon jvmTest --tests jp.ydog.herdr.kt.session.EventsCoreInteropTest.documentSubscriptionHasAnEmptySnapshotAndHearsDocumentChanges
' bash "$JAVA_HOME"
```

Check the Gradle test report to confirm that the selected test ran and was not skipped. Run `python3 -m unittest docs.inventory.test_generate.GenerateInventoryTests.test_document_only_sdk_mapping_is_source_bound` to verify that a changed upstream source drops the mapping.

### Typed file read

For `Core:crates/herdr-core/src/files.rs::reads_give_whole_lines_from_an_offset_within_a_byte_cap` at Core `d21484342a1431b018f41e753b328ad049983649`, `PinnedCoreFileReadSdkInteropTest.readsLinesAndRejectsInvalidRanges` exercises the generated `FileReadRpc` against the pinned binary. It checks offset 2 and limit 2 with all result metadata, the empty-file result, invalid zero and past-end offsets, a whole-line cutoff using multibyte UTF-8, and an oversized line of control characters rejected as `invalid_params`. The public RPC uses Core's fixed 8 MiB cap; the upstream unit test's injected 9- and 15-byte caps cannot be passed through the RPC. Its specific mixed short-line/control-character cutoff remains unverified through the SDK. The test configures a 9 MiB JSONL limit because the SDK default is 1 MiB. Other file RPC cases remain open. Run the full pinned suite and XML gate using the commands below.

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
