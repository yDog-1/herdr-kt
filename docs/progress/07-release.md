# Phase 7. Release

Read the [release requirements](../spec/release.md) and [upstream update rules](../spec/upstream.md#track-upstream-changes).

- [ ] **RELEASE-01** Prepare the README, KDoc, API reference, samples, compatibility table, changelog, and license files.
  - The README, [local API reference](../api.md), compatibility table, and changelog describe the current unpublished snapshot. Run `./gradlew dokkaGeneratePublicationHtml` to generate the reference. The [Maven consumer sample](../../scripts/release/consumer/README.md) resolves the JVM artifact from local Maven and covers RPC, events, terminal attach, disconnect, and a rejected RPC. It ran with JDK 17 against checksum-verified Core v0.1.23, commit `d21484342a1431b018f41e753b328ad049983649`, through `scripts/build-03/lifecycle.py`; the fixture verified daemon shutdown. `./scripts/upstream/verify-license-audit.sh` passed for the pinned Core and App. Source KDoc remains incomplete, and no API reference has been published. RELEASE-01 remains open.
- [x] **RELEASE-02** Produce Maven artifacts for JVM and Android. Resolve them in a clean consumer project, compile the sample, and run it.
  - `scripts/release/verify-maven.sh` publishes to a temporary Maven repository and runs a separate JVM consumer. Pass Gradle options such as `--offline` after the script name. Set `ANDROID_RELEASE_SMOKE=true` to publish the Android artifact, check its AAR variant, and run the consumer on a private Android 36 x86_64 emulator and ADB server. This mode needs the Android SDK system image and KVM.
  - The device test uses the published SDK's `JsonLineCodec` and checks its decoded result. A deliberately wrong expected value must fail before the positive assertion runs. Both modes passed with JDK 17 and Android SDK 36. The Android run used `--offline --max-workers=1 -Dorg.gradle.jvmargs='-Xmx1536m -XX:MaxMetaspaceSize=768m' -Pkotlin.compiler.execution.strategy=in-process`. An earlier default-memory attempt failed with compiler memory exhaustion; the bounded retry passed. No artifact was published externally. The temporary repository and build outputs are removed after each run.
- [ ] **RELEASE-03** Verify upstream change detection, regeneration, and regression checks.
  - The local contract comparator covers OpenRPC methods and components and independently diffs the wire document. It uses Python 3 and local files only; it does not fetch candidates, validate the entire OpenRPC metaschema, classify compatibility, or check implementation and official test changes. Review all reported changes, including wire changes, manually. Scheduled acquisition and execution, regeneration, and regression acceptance remain open.
  - The baseline is Core `v0.1.23`, commit `d21484342a1431b018f41e753b328ad049983649`: S03 `schema/hc.openrpc.json` and S05 `schema/README.md` (hashes in `upstream.lock`). With local checkouts at the pinned and candidate revisions, run from the SDK root:

    ```sh
    python3 scripts/upstream/contract_diff.py PINNED/schema/hc.openrpc.json CANDIDATE/schema/hc.openrpc.json PINNED/schema/README.md CANDIDATE/schema/README.md
    python3 -m unittest discover -s scripts/upstream -p 'test_contract_diff.py' -v
    ```

    The comparator exits 0 for no differences, 1 for differences, and 2 for bad input. It ignores JSON object-key and method-list order but preserves other array order. It rejects malformed JSON, duplicate keys, and decimal or exponent numbers that cannot round-trip through its JSON output without loss of precision or range. Schema diffs escape non-ASCII characters.

    The wire comparison treats CRLF and lone CR as LF. It still reports a missing final newline with `\ No newline at end of file`.

    The SHA-256-verified pinned files compared with themselves produced no differences. Separate changes to a method, a referenced component, and the wire document each produced a diff.
- [ ] **RELEASE-04** Verify [all final acceptance criteria](../spec/release.md#final-acceptance) against the same release candidate. Record development completion separately from external publication.
