# Display facts and active viewer size

At Core `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/m2.rs::display_facts_do_not_take_size_leadership_from_an_active_viewer` attaches viewers at 100 by 30 and 80 by 24, has the second type, then sends background FACTS from the first. The sender's ordered `terminal.get` and a separate size query both report 80 by 24. The pinned file SHA-256 is `8679b0032f18222e91b94768c606292fc410f12356483a2fef3823f885d0cfe4`.

The mandatory raw-wire witness `PinnedCoreAttachContractTest.displayFactsNeverTakeSizeLeadership` first gives the first viewer leadership with FOCUS, then confirms the second viewer takes it with DATA. It sends the first viewer's light background FACTS and checks the sender's ordered response and an independent control connection. It also checks cell facts, a later focus transition, and that FACTS is not program input. The separate active-grid witness covers alternating later typing; the idle-display witness covers subscribed program notifications. Neither substitutes for this sequence.

This is Core interoperability evidence, not an SDK session, renderer, or App test. The mapping remains partial and is not a release conformance claim. The official Rust test was not run.

## Verification

Run with default SIGHUP, Nix JDK 17, and the checksum-pinned official Core archive:

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks -Dorg.gradle.jvmargs=-Xmx3g -Pkotlin.daemon.jvmargs=-Xmx3g
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```
