# Self-attachment refusal

At Core `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/m2.rs:474-481` runs `hc attach $HC_TERMINAL_ID` inside its own terminal. The test checks that the terminal text contains `itself` and that the CLI exit status is not zero.

The pinned `src/attach.rs:167-173` rejects non-terminal input before making an RPC unless observation is requested. In the upstream test, the command runs in a PTY. `src/attach.rs:211-215` sends the caller identity with `terminal.attach`. The server's `src/api.rs:449-466` rejects a caller matching the resolved target with `refused` and a message containing `itself`. This is a server assertion, not merely a CLI guard.

`PinnedCoreSelfAttachTest.selfCallerIsRefusedButExternalViewerCanAttach` sends the matching caller through the generated framed binding. It checks the typed RPC exception code, kind, and message. An external viewer then attaches to the same live terminal as a positive control. The CLI's PTY output and exit status are excluded individually in the official evidence mapping. They are not SDK behavior. The Rust test was not run.

## Verification

Run with Nix JDK 17, default SIGHUP, and the checksum-pinned official Linux x86-64 Core:

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  java -version
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks -Dorg.gradle.jvmargs=-Xmx3g -Pkotlin.daemon.jvmargs=-Xmx3g
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

The fresh run passed Gradle `check`, `jvmCoreTest`, and the strict XML gate. Removing the new test's XML from a copy of the Core reports made the strict gate reject the missing identity.

The stock PR #28 `official_report.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exits 2 with `inventory SHA-256 mismatch`. A diagnostic call to its unchanged `report` function with inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and only the Core XML reports changed this case from `unmapped` to `passed` compared with the base mapping. No other Core case changed. Removing the new XML changed this case to `missing`. This diagnostic does not replace the stock reporter or establish release conformance.
