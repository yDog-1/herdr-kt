# Public terminal records

At Core commit `d21484342a1431b018f41e753b328ad049983649`, [`the_public_record_shows_facts_not_bookkeeping`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/tests/m1.rs#L125-L136) waits for a live terminal to print `hi`. It checks that a subsequent CLI `get` returns the terminal's address. It parses the CLI `get` and `label` JSON and checks that neither reserialized record contains the quoted tokens `news`, `seen`, `scope`, `holder`, or `printed`.

`PinnedCoreTerminalPublicRecordTest.getAndLabelReturnPublicTerminalRecords` uses a fresh pinned Core session in plain mode. After the terminal prints `hi`, it verifies that the typed label result contains the address and new label. The typed get result matches the address assigned at launch. The SDK's raw `HerdrSession.call` results for both methods contain the matching address, live state, arguments, and expected labels. Neither raw result has any of the five bookkeeping fields as a top-level member. The absence check runs before typed terminal decoding, so it does not infer what Core sent from the generated model.

The pinned [`terminal.get` and `terminal.label` handlers](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/api.rs#L320-L392) return `Public`, whose [serializer](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/terminals.rs#L424-L459) drops bookkeeping members from the terminal object. The [official evidence mapping](../../scripts/conformance/official-evidence.json) stays partial. The witness checks RPC members, not the upstream whole-record token scan over CLI output. It does not restrict the contents of free-form labels or check one-shot CLI exit statuses and stdout formatting. It does not change the per-RPC conformance ledger.

## Verification

Run from the repository root with Nix JDK 17, default SIGHUP, and the checksum-verified official Linux x86-64 Core:

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  java -version
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

Gradle `check`, `jvmCoreTest`, and the strict JUnit gate passed. Removing only this witness's report from a copy of the Core XML made the strict gate reject the missing required identity.

The stock PR #28 `official_report.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` still exits `2` with `inventory SHA-256 mismatch`. For a diagnostic, call the unchanged reporter's `report(inventory, mapping, results, digest=...)` with the full inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e`. Use only `build/test-results/jvmCoreTest` as JUnit input. Compare the `Core:` cases for the current and `6eb858a9` mappings on the same XML. Only this case moves from `unmapped` to `partial`, with both mapped assertions passing. With the witness omitted, the case becomes `missing`. This diagnostic does not establish release conformance. The pinned Rust test was not run.
