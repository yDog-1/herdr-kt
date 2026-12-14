# Conformance report evidence and blocker

This is a bounded assessment at SDK base `ff34b2db111987ef5011380331c302179f66c4f8`. It is not a conformance report or a release acceptance result.

## Real-server RPC evidence

The expected method set comes from `schema/hc.openrpc.json`, whose SHA-256 is pinned in `upstream.lock`. The existing `scripts/rpc_codegen.py` validates the schema hash, rejects duplicate method names, and extracts methods. A report must independently inspect callable bindings and must not treat generated method constants as proof of an implementation.

The `jvmCoreTest` gate has a required test-identity manifest in `scripts/build-03/jvm_core_required.tsv`. The manifest is not a method-to-assertion inventory. Several tests exercise Core through a raw connection, while others use typed SDK bindings. A passing test identity does not establish all required success and failure cases for a method. For example, `PinnedCoreRunExecSdkInteropTest` exercises typed `terminal.run` and `machine.exec` against Core, but its two passing tests do not establish all required method behavior. The scope of those tests is recorded in [the inventory](../inventory/README.md#local-run-and-exec-results).

A trustworthy method-level pass set needs an audited mapping from each method's required behavior, including relevant failure cases, to SDK test identities. It must reconcile that mapping with fresh results, retaining failed, skipped, and missing identities. The mapping must distinguish complete evidence from partial evidence and raw-wire tests. The current gate manifest does not provide that mapping. A report derived from it would either overstate coverage or omit known partial evidence. No executable method coverage report is added until that dependency is available. The schema denominator alone is not a useful pass/fail reconciliation.

## Gate run

On the base above, the following commands ran on Linux x86-64 with JDK 17:

```sh
python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon
python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest
```

The first command verified the official Core archive SHA-256 `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d` and passed. The second command reported `All required jvmCoreTest reports passed`. This establishes the existing gate result for that run, not typed RPC or full SDK conformance. An initial attempt with JDK 21 failed because Gradle could not find JDK 17; the commands above were rerun with JDK 17.

## Release acceptance handoff

Use one release candidate for the complete [final acceptance](../spec/release.md#final-acceptance) review. The following work remains open:

- Audit the official-test inventory and map each applicable SDK assertion to passing SDK tests. Finish the frame, event, capability, and stream-transition inventory and its SDK mappings.
- Verify every public typed RPC binding, parameter and result contract, and required real-server success and failure case. Generate machine-readable and human-readable reports from the pinned inventories and fresh results. Reject missing, failed, skipped, duplicate, and stale evidence.
- Complete the compatibility matrix, security and reliability checks, supported JVM, SSH, and Android execution, and required CI gates. Record line and branch coverage separately.
- Complete the README dependency and usage guidance, supported environments and SSH setup, KDoc and API reference, samples, compatibility table, changelog, and licensing review.
- Run the Android artifact in a clean consumer on a device or emulator. Verify upstream change detection, regeneration, and regressions. Keep external publication separate and obtain owner approval before publishing.

The authoritative checklist for release work is [phase 7](../progress/07-release.md). None of these open requirements is waived by the gate run above.
