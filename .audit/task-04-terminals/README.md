# TERMINAL-01 evidence

Scope: terminal attach, raw input and output, resize, focus, display facts, and detach against the
pinned Core. Automatic-input replies and size control (TERMINAL-02), and credit (CHANNEL-02), stay out.

Pins: Core v0.1.23 at `d21484342a1431b018f41e753b328ad049983649`; wire spec `schema/README.md` SHA-256
`fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`; OpenRPC `schema/hc.openrpc.json`
SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`. The interop runs used the
official binary that `scripts/build-03/lifecycle.py` downloads and checksum-verifies from
`releases.herdr.dev` for the pin above; the local record `/tmp/herdr-core-official-0123.V2SilE/herdr-core`
has SHA-256 `10efdba04b80f46be9c13a68fc28f9293084456f778f60c49f1ed0e4e6eedbee` and reports `hc 0.1.23`.

## Wire facts this work is built on

`wire-probe.py` drives the pinned binary directly with an isolated `HC_SESSION`, `HOME`, and XDG tree;
`wire-probe.log` records the run. Observed, and matched in the pinned sources:

- `terminal.attach` with `resize_notifications: true` replies `false` for an active viewer, because an
  active viewer sizes the terminal itself (`crates/herdr-core/src/api.rs` `terminal_attach`,
  `resize_notifications: p.observe && p.resize_notifications`).
- An observer that opts in replies `true` and receives RESIZE (4 bytes, `u16 LE` cols then rows) before
  its first paint, and again before every authoritative repaint that follows a grid change
  (`crates/herdr-core/src/viewers.rs` `attach` and `apply_size`).
- A viewer RESIZE changes the terminal record's `cols`/`rows` and makes that viewer the size owner.
- FOCUS with 1 makes the viewer the size owner again, and reaches a program in mode 1004 as `ESC[I`
  (lost focus keeps ownership, `ESC[O`). `crates/herdr-core/src/viewers.rs` `viewer_focus`.
- FACTS carries the schema `Display` JSON. The leading active viewer's facts become the screen display,
  so the program's OSC 10/11/12 and CSI 16t queries answer `rgb:rrrr/gggg/bbbb` and `ESC[6;h;wt`
  (`crates/herdr-core/src/viewers.rs` `viewer_facts`, `crates/ghostty-vt/src/tests.rs`). The probe
  sends `#445566`/`#112233`/`#778899`/`[7,14]` and the program reads back
  `rgb:4444/5555/6666`, `rgb:1111/2222/3333`, `rgb:7777/8888/9999`, and `ESC[6;14;7t`; the default
  display answers `rgb:ffff/ffff/ffff`, `rgb:2828/2c2c/3434`, and `ESC[6;20;10t` (seen in an earlier
  probe run), so the match cannot come from the defaults.
- A viewer CLOSE is answered with an empty CLOSE (`crates/herdr-core/src/server.rs`).

## Red and Green

- `compile-red.log` — the first Red is the missing API: `ChannelEvent.Resize`, `ChannelStream.resize`,
  `focus`, and `displayFacts` do not exist yet, so `TerminalFrameRoutingTest` does not compile.
- `routing-red.log` — the behavioral Red. With RESIZE routing removed from `HerdrSession.routeFrame` and
  the new tests compiled, 5 of 10 fail (`routesResizeToItsStreamInWireOrder`,
  `acceptsTheResizeOptInAndRoutesTheGrid`, `keepsAResizeThatFollowsDataAlreadyQueued`,
  `rejectsResizeOnAChannelNoStreamOwns`, `rejectsAResizeOfTheWrongLength`); the other 5 pass. The
  failure is the missing routing and nothing else.
- `routing-green.log` — `TerminalFrameRoutingTest` (12) and `ChannelRoutingTest` (15) pass once routing
  returns.
- `terminal-core-interop.log`, `terminal-core-interop.xml` — `TerminalCoreInteropTest`, 4 tests, 0
  skipped, 0 failures against the pinned official Core through `scripts/build-03/lifecycle.py` with
  `TMPDIR=/tmp`. The runner printed the observed `server.status` PID and confirmed it exited after
  `server stop`.
- `channel-core-interop.xml` — the two CHANNEL-01 pinned-Core tests in the same run, 0 failures, so the
  channel routing this change touches still holds.
- `full-check.log` — `./gradlew check` under `nix develop` (JDK 17 toolchain): 162 tests, 24 skipped
  (the pinned-Core cases, which need the isolated runner), 0 failed. It also runs `rpcCodegenTest` and
  `verifyRpcContracts`, so the regenerated `Display` encoder matches the pinned schema.
- `review.md` — the independent review and the disposition of each finding.

## The change

- `ChannelStream`: `resize(cols, rows)` sends kind 3 with `u16 LE` cols and rows, `focus(gained)` sends
  kind 4 with one byte, and `displayFacts(Display)` sends kind 5 with the generated encoder's JSON. All
  three share the DATA write guard, so a frame after a close fails like a write does.
- `ChannelEvent.Resize` joins the stream's ordered queue. RESIZE is charged to no byte budget and is
  delivered behind DATA that arrived first, so a confirmed observer applies the grid before the next
  paint.
- `HerdrSession.routeFrame`: channel 0 keeps only DATA; other channels route DATA, RESIZE, and CLOSE,
  and ignore the viewer-to-core kinds. A RESIZE that is not 4 bytes, or that names no stream, fails the
  session like the equivalent DATA and CLOSE cases.
- The `resize_notifications` refusal and `UnsupportedRpcFeatureException` are deleted. The generated
  `Display` encoder changed from `private` to `internal` in `scripts/rpc_codegen.py`, with the
  generator test updated, so the FACTS frame uses the schema-derived form rather than a second copy of
  the four field names.

## Follow-ups outside this checklist

- `docs/progress/04-channels.md` still says the `resize_notifications` opt-in is refused with
  `UnsupportedRpcFeatureException`, lists a `ChannelRoutingTest` case for that refusal, and counts 16
  cases there instead of 15. This change removes the refusal and the test. That checklist belongs to
  task/04-channels, so this work does not edit it.
- `README.md` and `docs/progress/03-typed-rpc.md` already claimed `terminal.attach` was unbound and
  refused, which stopped being true at `f5f8a4f`. Pre-existing; not touched here.

## Limits recorded, not claimed

- No `AUTOMATIC_INPUT` (kind 6): the attach reply confirms the capability, but the session still sends
  terminal-generated replies as DATA. TERMINAL-02 owns the negotiation and fallback.
- No size control, and no client-side coalescing of grids or supersession of pending paints. The SDK
  surfaces the order Core sends.
- No credit: CHANNEL-02 owns it, so a stream stops after Core's initial 256 KiB. The observer repaint in
  the interop test arrives inside that window.
- The wire probe's FACTS case shows the answers equal the facts sent after a one-byte DATA trigger; the
  SDK test asserts the same values, not a timing. Neither runs a before/after control in one session.
- `./gradlew check` skips the 24 pinned-Core cases, so CI alone does not repeat the interop proof. The
  isolated runner (`scripts/build-03/lifecycle.py`) is the only place those tests run.
