# M1 SSH login environment

At Core `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/m1.rs::programs_never_get_the_ssh_login_that_started_the_core` starts a session with a synthetic `SSH_CONNECTION`, runs `sh` through `hc run`, waits for it to finish, and checks `hc read` for `ssh=[]`. The source file SHA-256 is `830d5befc04566417130d0b14b1a8953e510714c4d1807b9be4caf03f8027792`.

`PinnedCoreChildEnvironmentTest.childDoesNotInheritCoreSshLogin` adds synthetic `SSH_CONNECTION`, `SSH_CLIENT`, and `SSH_TTY` to the fixture-owned `hc server start` launcher environment. The launcher starts the isolated Core; the later `hc connect` process and stop command receive the fixture's normal sanitized environment, not those synthetic values. Typed `terminal.run` and `terminal.read` observe that all three names are unset, not merely empty. The distinctive ordinary variable `HERDR_TEST_ORDINARY=fixture-control-7921` travels through the same launcher as a positive control. The fixture owns its Core session and temporary directories; the test uses no SSH connection or credentials.

The pinned `platform/mod.rs` defines the three SSH login names and removes them in `program_env`. Unix login capture preserves those names for the Core launch, while the Linux service and macOS launchd routes have their own environment handling. This witness exercises explicit local `hc server start` followed by `connect`; it does not establish behavior for implicit startup, a systemd or launchd service, or an SSH transport. It does not test raw JSON-RPC, `hc run` or `hc read` CLI behavior, or their process exit statuses. The evidence mapping is therefore partial.

## Verification

With Nix JDK 17 and default SIGHUP, the report and gate self-tests passed, followed by a fresh `check` and `jvmCoreTest` against the official archive verified as SHA-256 `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`. The strict JUnit gate passed. Removing exactly the new witness identity from a copy of the XML made the gate reject that missing identity.

```sh
python3 scripts/conformance/test_report.py
env --default-signal=HUP nix develop --command bash -c 'set -e
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

The unchanged PR #28 `official_report.py` and `junit.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exit 2 with `inventory SHA-256 mismatch`. Calling the same `report` function with the current inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and the fresh JUnit results changes only this case from `unmapped` to `partial` across all 702 inventory rows. This diagnostic is not a release pass. The inventory and pins are unchanged.
