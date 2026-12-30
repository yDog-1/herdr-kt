# In-band resize report ownership

Core v0.1.23 commit `d21484342a1431b018f41e753b328ad049983649`, official ID [`Core:crates/herdr-core/tests/m2.rs::in_band_resize_reports_belong_to_the_viewer_not_the_core`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/tests/m2.rs#L138-L155), file SHA-256 `8679b0032f18222e91b94768c606292fc410f12356483a2fef3823f885d0cfe4`.

The official probe requests DEC mode 2048 before attaching a 100×30 viewer. After the viewer resizes the grid to 90×20, the probe completes three timed PTY reads without seeing an escape byte. The upstream viewer checks the resulting text on its Ghostty grid.

`TerminalViewerControlInteropTest.inBandResizeReportsStayWithTheViewer` already checks that a deliberately distinct viewer-supplied automatic report reaches the 90×20 program. Its fixed-length read can detect an earlier unexpected report but cannot detect bytes after the expected prefix. It is not a required `jvmCoreTest` witness.

The [official ledger](../../scripts/conformance/official-evidence.json) maps the missing no-input case to `jp.ydog.herdr.kt.conformance.PinnedCoreInBandResizeTest.resizeChangesTheGridWithoutInjectingAnInBandReport`. It attaches first so it can assert the live DECSET 2048 and READY bytes on SDK DATA. It asserts the initial 100×30 and post-RESIZE 90×20 grids via typed `terminal.get`. After confirming the resize, it releases the probe's three timed, raw PTY reads and asserts an empty hex capture between the output markers. No viewer input is sent. Coverage is **partial**: this witnesses the SDK boundary, not the upstream attach-after-DECSET ordering, Ghostty rendering or mode state, or App report generation. The official Rust test was not run.

## Verification

With Nix JDK 17 and default SIGHUP, `check jvmCoreTest --no-daemon --rerun-tasks` passed via `scripts/build-03/with_pinned_core.py`, using the checksum-verified official Linux x86-64 archive (`c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`). The strict XML gate and conformance reporter unit tests also passed. The [official report](official-report.md) shows this case as `partial` with a passing required witness; the report still exits 1 for incomplete coverage.

- Injecting `ESC [8;20;90t` as synthetic viewer DATA before releasing the PTY reads failed the empty-input assertion with hex `1b 5b 38 3b 32 30 3b 39 30 74`. Removing the injection passed.
- Removing only the witness XML from a copy of the fresh results made the strict gate reject the exact missing identity and the official report mark this case `missing`.
- Emptying only this case's `assertions` array in a copy of the ledger made the official reporter reject the mapping with exit 2.
