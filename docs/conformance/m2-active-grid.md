# Active viewer grid leadership

At Core `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/m2.rs::size_follows_the_last_active_typing_viewer` checks the terminal record's grid after active attaches, focus, an observer attach, resize, and active viewer departure. The pinned file SHA-256 is `8679b0032f18222e91b94768c606292fc410f12356483a2fef3823f885d0cfe4`. Despite its name, the upstream case uses focus and resize rather than DATA to change leadership.

`PinnedCoreActiveGridTest.gridFollowsActiveViewersAndReturnsHeadless` uses raw framed connections and `terminal.get`. It checks those grid transitions and alternating DATA from the two active viewers. The observer stays connected when the grid returns to headless size. The existing negotiated observer resize and backlog tests and the legacy observer test cover separate delivery contracts. This fixture does not exercise the SDK, the program's WINCH output, a Ghostty renderer, or the App. The initial-observer case is separate.

## Verification

With default SIGHUP and Nix JDK 17, `python3 scripts/build-03/test_jvm_core_gate.py` passed. The focused fixture passed against the pinned Core. A fresh `check jvmCoreTest --rerun-tasks` through `scripts/build-03/with_pinned_core.py` and the strict `jvm_core_gate.py build/test-results/jvmCoreTest` passed. The Core archive SHA-256 was `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`. Removing this fixture's one-case XML report from a copy made the gate reject the exact missing test identity.

The unchanged PR #28 official reporter at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exits 2 with `inventory SHA-256 mismatch`. A diagnostic call to its unchanged `report` function with the current inventory digest processed 702 rows. Comparing the committed mapping with this mapping changed only this case, from `unmapped` to `partial`. This is not release conformance and the official Rust test was not run.
