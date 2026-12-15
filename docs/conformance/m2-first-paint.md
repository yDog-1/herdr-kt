# First paint and live input

At Core `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/m2.rs:24-33` waits for initial output before attaching a framed viewer. It checks the rendered initial text, sends DATA containing `hello\r`, and checks the rendered live response. The viewer in `tests/common/framed.rs` is a framed client, not the `hc attach` CLI relay.

`PinnedCoreM2FirstPaintTest.firstPaintThenLiveBytesAndTyping` uses typed RPC and the SDK channel against the pinned binary. It waits for `terminal.read` to find the initial text, checks the first channel DATA event for that text, sends input, and waits for the response. The SDK delivers bytes and does not render a terminal screen. This witness does not establish CLI relay behavior or terminal rendering.

## Verification

Run with Nix JDK 17 and default SIGHUP:

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks -Dorg.gradle.jvmargs=-Xmx3g -Pkotlin.daemon.jvmargs=-Xmx3g
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

The checksum-pinned Core run passed `check`, `jvmCoreTest`, and the strict gate. Removing the witness XML from a copy of the reports made the gate reject its missing identity.

The stock PR #28 official reporter uses a different inventory digest. A Core-only diagnostic using its unchanged `report` function and the current inventory digest changed this case from `unmapped` to `passed`; no other case changed. This does not establish release conformance. The official Rust test was not run.
