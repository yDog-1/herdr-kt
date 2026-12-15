# Caller-conditioned routed relative cwd

At Core commit `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/exec.rs::a_relative_folder_there_starts_in_its_home_never_where_its_core_runs` exercises relative working directories on a routed peer. `PinnedCoreRoutedRelativeCwdTest.routedRelativeCwdUsesPeerHomeWithCaller` covers the caller-conditioned typed `terminal.run` part. It starts the peer from its scratch directory with a distinct HOME, creates `app` under both, and puts different markers in them. A local caller runs a child on `rohan` with `cwd=app`. The test checks the child's actual `pwd`, marker, exit code, and typed `terminal.get` cwd. The route is a local process bridge, not SSH.

The [partial mapping](../../scripts/conformance/official-evidence.json) does not cover `machine.exec`, `file.read`, CLI parsing, or real SSH. It does not assert a general relative-cwd rule or SDK default. The pinned Rust test was not run.

## Verification

With default SIGHUP and Nix JDK 17, the checksum-pinned Core archive (`c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`) passed:

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

As a focused negative control, removing the `caller` parameter failed the output assertion: the child printed scratch `app` and `launch-marker` instead of HOME `app` and `home-marker`. Restoring the actual caller passed. Removing the test's XML from a copy of the fresh reports made the strict gate exit 1 with missing identity `('jp.ydog.herdr.kt.conformance.PinnedCoreRoutedRelativeCwdTest', 'routedRelativeCwdUsesPeerHomeWithCaller')`.

The unchanged PR #28 `official_report.py` and `junit.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exited 2 with `inventory SHA-256 mismatch` in stock mode. Calling its unchanged `report` function with the explicit current inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` read 702 cases. Against the same XML, this case alone changed from `unmapped` to `partial` among Core cases. With its XML omitted it became `missing`. This diagnostic does not establish release conformance.
