# CHANNEL-01 evidence

Scope: logical channel routing, the attach reply followed by immediate data, and channel closure.
Credit and flow control (CHANNEL-02) are not implemented here.

Pins: Core v0.1.23 at `d21484342a1431b018f41e753b328ad049983649`; wire spec `schema/README.md` SHA-256
`fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`; runtime binary
`/tmp/herdr-core-official-0123.V2SilE/herdr-core` SHA-256 `10efdba04b80f46be9c13a68fc28f9293084456f778f60c49f1ed0e4e6eedbee`, reports `hc 0.1.23`.

## Wire facts this work is built on

`wire-probe.py` drives the pinned binary directly with an isolated `HC_SESSION`, `HOME`, and XDG tree.
`wire-probe.log` records the run. Observed:

- `terminal.attach` replies on channel 0 with `{"automatic_input":true,"channel":1,...}`.
- The first paint arrives as DATA on the new channel immediately after the reply, then program output.
- A viewer CLOSE with an empty payload is answered by an empty CLOSE on the same channel.
- Channel 0 RPC keeps working after the detach.

The pinned Core source matches: `crates/herdr-core/src/remote.rs` registers a stream from
`reply["result"]["channel"]` before it hands the reply to the caller, and
`crates/herdr-core/src/server.rs` answers `(ch, CLOSE)` with `out.close(ch, b"")` after `detach`.

## Red and Green

- The first Red was a compile failure, because the channel API did not exist yet; that run is described
  here rather than kept.
- `channel-red.log` — the behavioral Red. With the channel registered only after the reply reached the
  caller, `keepsTheFirstPaintThatArrivesWithTheAttachReply` and `endsTheStreamWithTheReasonCoreSent`
  failed with `SessionException: Core sent DATA on unregistered channel 1`. That is the dropped-first-paint
  defect, and the other five tests already passed, so the failure is the ordering bug and nothing else.
- `channel-green.log` — the tests pass once the reply routing registers the channel before the waiting
  call resumes, and again after the review fixes.
- `channel-routing-tests.xml` — the JUnit result of the 16 unit tests.
- `channel-core-interop.log`, `channel-core-interop.xml`, `session-core-interop.xml`,
  `remaining-bindings-core-interop.xml` — the session suite (90 tests, 17 of them with the pinned Core)
  through `scripts/build-03/lifecycle.py` with `TMPDIR=/tmp` and the isolated Gradle home. The runner
  printed the observed `server.status` PID and confirmed it exited after `server stop`.
- `full-check.log` — `./gradlew check` with the JDK 17 toolchain: 147 tests, 20 skipped (the pinned-Core
  cases, which need the isolated environment), 0 failed.
- `review.md` — the independent review and the disposition of each finding.
- `channel-table-mutation.log` — the schema-to-session channel-table check failing on a real mutation.

## Base problems found while running the suite

`codec-interop-base.log` is the same isolated codec run on the stashed base tree, so this is not caused by
this change: `JsonLineCodecCoreInteropTest` fails in both of its tests because the first test's cleanup stops
the shared isolated Core and the second test then finds the recorded PID gone. `LocalProcessTransportTest`
fails the same way in a full-suite run. Each passes only when run alone.

## Limits recorded, not claimed

- No credit accounting: Core sends at most the initial 256 KiB before a viewer grants credit, and this
  session never grants it. CHANNEL-02 owns credit, the 4 MiB repaint threshold, and slow-consumer bounds.
- A stream buffers `SessionLimits.maxBufferedStreamBytes` (default 4 MiB, Core's own backlog threshold)
  for a reader that stops reading, always accepts one frame, and ends with a `SessionException` past the
  budget. The bound is by bytes, not frames, so a fast reader loses nothing.
- A `terminal.attach` that asks for `resize_notifications` is refused with
  `UnsupportedRpcFeatureException` until RESIZE frames route onto a stream (TERMINAL-02).
- The session keeps one registry entry per channel it ever opened until the session closes, so a caller can
  still drain a stream Core already closed.
