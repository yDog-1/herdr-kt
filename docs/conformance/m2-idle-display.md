# Idle display changes

At Core `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/m2.rs::display_changes_notify_an_idle_subscribed_program` checks display notifications and later queries. The existing mandatory `PinnedCoreAttachContractTest.displayFactsNeverTakeSizeLeadership` checks that FACTS does not take size leadership or become program input. It does not check notifications to a subscribed program.

The mandatory raw-wire witness `PinnedCoreAttachContractTest.displayChangesNotifyIdleSubscribedProgram` starts a fixture-owned program, attaches with a dark background, and waits for the program to enable DEC 2031 and emit READY. The program then reads without producing output. Light and dark FACTS updates yield the exact light and dark replies at its PTY. This is Core interoperability evidence, not an SDK session test or terminal renderer test. The SDK does not render terminals. The test makes no claim about App capability negotiation.

The witness does not cover the upstream test's repeated or empty updates, foreground preservation after leadership changes, or subsequent foreground, background, and mode query replies. The mapping remains partial.

## Verification

From the repository root with Nix JDK 17 and default SIGHUP:

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks -Dorg.gradle.jvmargs=-Xmx3g -Pkotlin.daemon.jvmargs=-Xmx3g
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

The preflight, fresh `check` and `jvmCoreTest`, and strict gate passed. The downloaded Core archive SHA-256 was `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`. Removing only `jp.ydog.herdr.kt.conformance.PinnedCoreAttachContractTest.displayChangesNotifyIdleSubscribedProgram` from copied JUnit results made the strict gate report that exact missing identity.

The stock PR #28 official reporter at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exits 2 with `inventory SHA-256 mismatch`. A diagnostic call to its unchanged `report` function with the current inventory digest reports this case as `partial` and its witness as `passed`. That diagnostic is not release conformance. The official Rust test was not run.
