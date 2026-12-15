# Pinned `terminal.put` outcomes

Core v0.1.23 at `d21484342a1431b018f41e753b328ad049983649` implements whole-file put in `crates/herdr-core/src/api/put.rs::terminal_put` and stages files in `src/put.rs::stage`. This audit does not cover the separate chunked upload RPCs.

`PinnedCoreUploadRpcProofTest.wholePutWorksInPlainAndFramedModes` is an existing mandatory Core witness. In each mode it checks the typed result's byte count and path, the file contents, a collision-renamed second file and its contents, and invalid base64's error kind. `wholePutRejectsMissingTerminal` checks the typed `-32000 not_found` error in both modes. The fixture owns the Core, terminal and scratch directory. No path-escape inputs are used.

The RPC ledger remains **partial**. The following whole-put outcomes are not established by these witnesses:

- Empty payload and its returned byte count and contents.
- Exactly 8 MiB and over-limit payloads, including the early encoded-length rejection.
- A finished terminal and its `finished` error.
- Malformed terminal selectors and their errors.
- Staging I/O failures, including permission denial, and the `internal` error.
- Filename cleanup and collision cases beyond the single extension-bearing collision tested.
- Routed success, unknown or unreachable machines, incompatible peers, and loss or timeout during forwarding.
- Whether a failed write can leave a partial file, and concurrent puts or terminal removal during a put.

## Verification

Run from the repository root as a non-root user. Nix supplies JDK 17; the wrapper freshly downloads and verifies the official Core archive against `upstream.lock`.

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  test "$(id -u)" -ne 0
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/conformance/test_report.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest
  python3 scripts/conformance/report.py --results build/test-results/jvmCoreTest > rpc-report.json'
```

The wrapper verified archive SHA-256 `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`. Gradle `check` and `jvmCoreTest`, both Python self-tests, and the strict XML gate passed. The Core-only RPC report exited 1 and listed `terminal.put` as partial with both mapped test identities passed. The new identity is in `scripts/build-03/jvm_core_required.tsv`. Removing only its result from a copy of the Core XML made the strict gate reject the missing identity. The gate logic is unchanged.
