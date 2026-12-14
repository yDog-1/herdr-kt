# Storage RPC conformance

The storage rows cover the [pinned Core 0.1.23 source](https://github.com/herdrdev/herdr-core/tree/d21484342a1431b018f41e753b328ad049983649) and the official Linux x86_64 binary. The schema is [`schema/hc.openrpc.json`](../../schema/hc.openrpc.json), SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`. [`payload-evidence.json`](payload-evidence.json) gives the exact fixture digest and compiled test IDs. [`rpc-evidence.json`](rpc-evidence.json) gives the exact Core test IDs. The tests in each Core row establish the scope together.

| Method | Schema in `crates/herdr-core/src/api/types.rs` | Handler and observed behavior |
| --- | --- | --- |
| `doc.get` | `DocGetParams` requires `name` and accepts an omitted, null, or string `on`. `DocGetResult` requires opaque JSON `value` and unsigned 64-bit `version`. | `api/doc.rs::doc_get` checks the name in `addr.rs::check_name`. An unwritten document returns null and version zero. Clearing a document retains its version after restart. Peer reads preserve address-shaped strings inside JSON. |
| `doc.set` | `DocSetParams` requires `name`, any JSON `value` including null, and unsigned 64-bit `version`. `on` is optional and nullable. `DocSetResult` requires the advanced version. | `api/doc.rs::doc_set` accepts up to 1 MiB of serialized JSON, rejects invalid names and stale versions, and persists the change. Setting null clears the value. The live test observes the document event for both write and deletion. |
| `file.read` | `FileReadParams` and `FileAt` require `path`. `cwd`, `on`, `offset`, and `limit` are optional and nullable. `FileReadResult` requires `text`, `first`, `last`, and `lines`. The three counts use `usize`. | `api.rs::file_read` calls `files.rs::read`. The default offset is one. A zero limit returns no lines. The handler keeps line endings and caps the escaped reply at 8 MiB. It rejects invalid ranges and sources over 64 MiB, and distinguishes missing, non-regular, and non-UTF-8 files. |
| `file.write` | `FileWriteParams` and `FileAt` require `path` and string `data`. `cwd` and `on` are optional and nullable. `FileResult` requires string `path` and `usize` `bytes`. | `api.rs::file_write` calls `files.rs::write` and `swap_in`. Core caps the decoded bytes at 8 MiB and rejects malformed base64 or oversized data before replacing the file. The test verifies parent creation, link following, preserved mode, and a reader that retains the old content. |
| `file.edit` | `FileEditParams` and `FileAt` require `path` and an array of `Edit` objects with string `old` and `new`. `cwd` and `on` are optional and nullable. The result is `FileResult`. | `api.rs::file_edit` calls `files.rs::edit` and `apply`. Every edit matches the original file. Missing, duplicate, or overlapping matches leave it unchanged. Core rejects empty edit lists, empty `old` strings, and invalid sources. Successful edits follow links and preserve mode. |

All five bindings route explicitly to a second isolated Core and preserve `machine_unknown` for an unknown alias. File paths without `cwd` use the local Core's working directory or the peer's home, as defined by `exec.rs::folder`.

The document tests cross-check `crates/herdr-core/tests/docs.rs::documents_are_versioned_persisted_and_evented`. The file tests cross-check `crates/herdr-core/tests/files.rs::files_are_written_read_and_edited_here_and_on_a_machine` and `a_write_swaps_the_file_in_whole_and_keeps_what_it_was` through SDK calls instead of CLI commands.

The independent Draft 7 check reads the [storage fixture](../../src/jvmTest/resources/contracts/storage-rpc.json) and resolves the pinned parameter and result schemas. The compiled test compares the emitted JSON-RPC request with the fixture and the decoded result with literal Kotlin values. These methods have no enums. `files.rs` imposes semantic limits that the schemas do not encode, so an offset of zero and an empty edit array validate structurally and still fail on Core. To exercise the Core size limits in plain mode, set `SessionLimits.jsonLine.maxLineBytes` above the normal SDK default. The new plain-mode tests use 12 MiB to fit an 8 MiB input after base64 encoding and JSON framing.

## Decoder mutation results

Each test failed against the checksum-verified official binary with the SDK decoder changed. The expected values and server inputs were unchanged. The shared `FileResult` decoder mutation failed a separate live test for each file-writing binding.

| Method | Test in `jp.ydog.herdr.kt.conformance.PinnedCoreStorageContractTest` | Mutated decoder output | Observed assertion difference |
| --- | --- | --- | --- |
| `doc.get` | `docGetKeepsTombstoneAndChecksNameLength` | Add one to `DocGetResult.version`. | Expected version `0`, got `1`. |
| `doc.set` | `docSetEnforcesSerializedSizeAndEmitsSuccessfulVersions` | Add one to `DocSetResult.version`. | Expected version `1`, got `2`. |
| `file.read` | `fileReadAndEditRejectOversizedSource` | Append `!` to `FileReadResult.text`. | Expected `""`, got `"!"`. |
| `file.write` | `fileWriteFollowsLinksAndKeepsOldReader` | Add one to `FileResult.bytes`. | Expected `3`, got `4`. |
| `file.edit` | `fileEditPreservesLinkAndRejectsWrongKinds` | Add one to `FileResult.bytes`. | Expected `7`, got `8`. |

## Verification commands

Run from the repository root in the Nix development shell. The reporters exit `1` while other methods remain partial or unmapped. Check the five storage rows for `passed` in both JSON reports.

```sh
./gradlew cleanJvmTest check
python3 scripts/build-03/with_pinned_core.py -- ./gradlew cleanJvmCoreTest jvmCoreTest
python3 scripts/conformance/payload_report.py --results build/test-results/jvmTest > payload-report.json
python3 scripts/conformance/report.py --results build/test-results/jvmCoreTest > rpc-report.json
```

The storage rows do not certify every Core I/O fault, crash schedule, or peer negotiation result. They do not change the status of other RPCs.
