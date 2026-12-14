# Phase 7. Release

Read the [release requirements](../spec/release.md) and [upstream update rules](../spec/upstream.md#track-upstream-changes).

- [ ] **RELEASE-01** Prepare the README, KDoc, API reference, samples, compatibility table, changelog, and license files.
- [x] **RELEASE-02** Produce Maven artifacts for JVM and Android. Resolve them in a clean consumer project, compile the sample, and run it.
  - `scripts/release/verify-maven.sh` publishes to a temporary Maven repository and runs a separate JVM consumer. Pass Gradle options such as `--offline` after the script name. Set `ANDROID_RELEASE_SMOKE=true` to publish the Android artifact, check its AAR variant, and run the consumer on a private Android 36 x86_64 emulator and ADB server. This mode needs the Android SDK system image and KVM.
  - The device test uses the published SDK's `JsonLineCodec` and checks its decoded result. A deliberately wrong expected value must fail before the positive assertion runs. Both modes passed with JDK 17 and Android SDK 36. The Android run used `--offline --max-workers=1 -Dorg.gradle.jvmargs='-Xmx1536m -XX:MaxMetaspaceSize=768m' -Pkotlin.compiler.execution.strategy=in-process`. An earlier default-memory attempt failed with compiler memory exhaustion; the bounded retry passed. No artifact was published externally. The temporary repository and build outputs are removed after each run.
- [ ] **RELEASE-03** Verify upstream change detection, regeneration, and regression checks.
  - `python3 scripts/upstream/detect.py` uses PyYAML 6.0.4, Git, and temporary bare clones to compare the latest strict stable Core tag and App default-branch HEAD with `upstream.lock`. Git subprocesses have 120-second deadlines and isolated configuration. The detector verifies pinned tags, commits, and recorded source hashes; it does not execute upstream code or alter pins. Exit 0 means unchanged, 1 means changes require review, and 2 means detection failed. It prints JSON with contract differences and changed paths, not a compatibility verdict. Full clones can consume significant network and disk space.
  - `.github/workflows/upstream-detection.yml` runs fixture tests on relevant pull requests and checks upstream weekly or on manual dispatch. Changed results produce a warning and report in the run log; acquisition or comparison failures fail the job separately. The workflow requires no publishing credentials and does not create commits. It has not yet run on GitHub at this branch.
  - The local contract comparator covers OpenRPC methods and components and independently diffs the wire document. It does not validate the entire OpenRPC metaschema or classify compatibility. Review all reported source and official test paths, contract differences, and wire changes manually. Regeneration, updated test inventory, and regression acceptance against supported versions remain open; detection alone is not upgrade acceptance.
  - Fixture tests cover changed, unchanged, and failure results: `python3 -m unittest discover -s scripts/upstream -p 'test_*.py' -v`. A read-only live run returned Core `v0.1.23` at `d21484342a1431b018f41e753b328ad049983649` unchanged and App HEAD `3b155aa71d8945d8fc3c5fbeb2be9ac711ce7885` changed from `4e6c8b3b3a146925aeae9069d4c06d328c2c44a1`; `src/hc.rs` is among the paths requiring review.
  - The baseline is Core `v0.1.23`, commit `d21484342a1431b018f41e753b328ad049983649`: S03 `schema/hc.openrpc.json` and S05 `schema/README.md` (hashes in `upstream.lock`). With local checkouts at the pinned and candidate revisions, run from the SDK root:

    ```sh
    python3 scripts/upstream/contract_diff.py PINNED/schema/hc.openrpc.json CANDIDATE/schema/hc.openrpc.json PINNED/schema/README.md CANDIDATE/schema/README.md
    python3 -m unittest discover -s scripts/upstream -p 'test_contract_diff.py' -v
    ```

    The comparator exits 0 for no differences, 1 for differences, and 2 for bad input. It ignores JSON object-key and method-list order but preserves other array order. It rejects malformed JSON, duplicate keys, and decimal or exponent numbers that cannot round-trip through its JSON output without loss of precision or range. Schema diffs escape non-ASCII characters.

    The wire comparison treats CRLF and lone CR as LF. It still reports a missing final newline with `\ No newline at end of file`.

    The SHA-256-verified pinned files compared with themselves produced no differences. Separate changes to a method, a referenced component, and the wire document each produced a diff.
- [ ] **RELEASE-04** Verify [all final acceptance criteria](../spec/release.md#final-acceptance) against the same release candidate. Record development completion separately from external publication.
