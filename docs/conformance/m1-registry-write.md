# Registry write failure

At Core `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/m1.rs::a_failed_registry_write_does_not_hide_command_results` replaces the fixture's `terminals.json` with a directory so the final rename fails. `PinnedCoreRegistryFailureTest.typedCommandsContinueAcrossRegistryRenameFailures` uses the same obstacle in its isolated fixture. Typed label reports `unavailable`, and typed get shows the in-memory label change. Typed send, keys, wait, interrupt, and read continue while saves fail. After removing the obstacle, typed label and get show recovery. A second obstacle still permits a typed stop acknowledgment.

The [official mapping](../../scripts/conformance/official-evidence.json) remains partial. The test does not independently check the terminal and Core process exits. CLI formatting and one-shot exit statuses are not SDK results. The upstream Rust test passed as a source-built diagnostic before this change; it is not a substitute for this SDK witness.

## Verification

On Nix JDK 17 with default SIGHUP, the following passed with the checksum-pinned official Core binary:

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

Removing the new test's XML from a copy of the results made the strict gate reject its missing identity. The unchanged PR #28 official reporter at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exits 2 on its stock inventory digest. Calling its `report` with the actual inventory SHA-256 `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and the fresh Core XML changes only this Core case from `unmapped` to `partial` compared with the base mapping. With the test omitted, it reports `missing`. This diagnostic does not establish release conformance.
