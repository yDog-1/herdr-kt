# CHANNEL-02 evidence

Scope: credit and flow control for a framed stream, bounded memory for a caller that stops reading,
and progress of channel 0 while a stream is stalled. CHANNEL-01's records in this folder stay as
they are.

Pins: Core v0.1.23 at `d21484342a1431b018f41e753b328ad049983649`; wire spec `schema/README.md` SHA-256
`fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`; runtime binary
`/tmp/herdr-core-official-0123.V2SilE/herdr-core` SHA-256
`10efdba04b80f46be9c13a68fc28f9293084456f778f60c49f1ed0e4e6eedbee`, reports `hc 0.1.23`. Pinned
sources read at `/tmp/herdr-core-inventory-task00` (commit `d214843`).

## Wire facts this work is built on

- `crates/herdr-core/src/wire.rs`: a stream starts with `WINDOW` = 256 KiB of credit, a DATA frame
  carries at most `CHUNK` = 16 KiB, `MAX_PENDING` = 4 MiB of queued output triggers a repaint, and a
  CREDIT payload is the consumed byte count as a little-endian u32.
- `crates/herdr-core/src/server.rs` `read_frames`: a viewer's `(channel, CREDIT)` with a 4-byte
  payload is the only thing that adds to that stream's credit; anything else is ignored.
- `crates/herdr-core/src/attach.rs`: the official client sends one CREDIT per DATA frame, carrying
  `payload.len()`, after it has shown the bytes.
- `crates/herdr-core/tests/m2.rs::a_stalled_viewer_blocks_nobody_and_catches_up_with_a_repaint` is the
  official case this work mirrors: a stalled viewer receives no more than the window, its own channel
  0 still answers at once, and reading again catches up.
- The pinned Core sends CREDIT toward a client only when relaying a stream to a peer Core
  (`remote.rs`), so a plain SDK session never receives one.

## Design

`ChannelStream` is the only place a caller takes stream bytes, so it is the only place credit is
granted. Every `ChannelEvent.Data` that `receive()` hands over sends exactly one CREDIT frame on that
channel carrying the event's byte count as a little-endian u32. Credit follows consumption, so a
caller that stops reading grants nothing and Core keeps no more than its 256 KiB window in flight.

The credit frame is written with `NonCancellable` and bounded by the session request timeout.
`receive()` now performs a write, and a caller cancelled during it would otherwise turn a 13-byte
bookkeeping frame into `Channel write failed` and kill the whole session; an interrupted frame must
not happen, and a reader that walks away must not take other channels down. The timeout keeps the
non-cancellable window bounded: a Core that stops reading cannot pin that caller forever, and a write
that runs out of time fails the session the way any other failed write does.

Two cases pin this. `keepsTheSessionAliveWhenACallerCancelsMidCredit` holds the credit write, cancels
the read, releases the write, and requires the credit to land and `server.status` to answer; with the
`NonCancellable` guard removed it fails with `SessionException: Channel write failed`.
`givesUpOnACreditWriteThatCannotComplete` holds the write and never releases it under a 100 ms request
timeout, and requires the read to finish and the session to be closed; with only the timeout removed
it fails at its own 2 s deadline (`channel-02-mutation-unbounded-credit.log`).

Rejected: crediting on arrival instead of consumption (the client buffer becomes the only bound and a
stalled caller fills the 4 MiB budget and fails), a separate credit ledger (one caller, one rule),
letting a cancelled read tear down the session (above), and leaving EVENT-01's credit in
`ChannelNotificationSource` (two credit paths on one channel would double Core's window). The events
layer now relies on the stream, and `EventSubscriptionTest` (17 cases) still passes. The reviewer
confirmed the double-credit hazard is covered: crediting twice per event makes that suite fail.

## Red and Green

- `channel-02-red.log` — the behavioral Red at the pre-implementation head. No CREDIT frame is sent at
  all, so `creditsEachFrameTheCallerReads` (since renamed `creditsExactlyTheBytesTheCallerReads`),
  `creditsOnlyTheStreamItReadFrom`, and `grantsNoCreditForAGridAnnouncement` failed. The cases that
  guard invariants holding with or without credit passed.
- `channel-02-green.log` — the 7 unit cases plus `ChannelRoutingTest` (15) and `EventSubscriptionTest`
  (17) pass at the final head.
- `channel-02-credit-tests.xml` — JUnit result of the 7 unit cases.
- `channel-02-mutation-no-credit.log` — the mutation check at the final head. With the credit line
  disabled, the pinned-Core flood test times out after 20 s at the starting window and 5 of the 7 unit
  cases fail, so the tests do catch the stall they claim to. It doubles as the final-head Red.
- `channel-02-mutation-unbounded-credit.log` — with only the credit write's deadline removed, the
  give-up case fails at its own deadline, so that bound is tested too.
- `channel-02-core-interop.log`, `channel-02-core-interop.xml` — the pinned-Core class through
  `scripts/build-03/lifecycle.py` with `TMPDIR=/tmp`: 2 tests, 0 skipped, 0 failed, and the observed
  `server.status` PID exited after `server stop`.
- `channel-02-full-check.log` — `./gradlew check` with the JDK 17 toolchain: 220 tests, 29 skipped
  (the pinned-Core cases, which need the isolated environment), 0 failed; detekt and ktlint clean.
- `channel-02-review.md` — the independent review and the disposition of each finding.
- `channel-02-todo.md` — the checklist and the design note.

## What the pinned-Core cases assert

- `creditsExactlyTheBytesTheCallerReads` and its neighbours assert the accounting rule rather than a
  frame count: after every read the credited bytes may not run ahead of the bytes the caller has
  taken, at the end they add up to them, each CREDIT is one little-endian u32 on the stream's channel,
  nothing is credited before a read, and a grid announcement, a close, and data drained after a close
  are never credited. A batched implementation would pass, as Core only needs the total; crediting the
  still-buffered bytes early fails the prefix check.
- `keepsDeliveringPastTheStartingWindowOnThePinnedCore`: the program waits for a line of input, so the
  caller attaches before any output exists; the caller then reads a 1 MiB flood to its `DONE` marker
  and must receive at least the whole 1 MiB. Without credit this stops at 256 KiB.
- `boundsAStalledCallerAndKeepsChannelZeroAnsweringOnThePinnedCore`: same gated flood, but the caller
  reads nothing. The stream must settle at exactly the 256 KiB window, must not grow over the next
  200 ms, `server.status` on channel 0 must answer within 2 s, and reading again must deliver the
  whole flood. 1 MiB is below Core's 4 MiB repaint threshold, so nothing is dropped and the assertion
  is about credit, not about a repaint.

## Limits recorded, not claimed

- The SDK does not validate an incoming CREDIT, because the pinned Core never sends one to a plain
  viewer. The frame stays ignored on channel 0 and on streams, as before.
- A stalled caller holds up to Core's 256 KiB window; `SessionLimits.maxBufferedStreamBytes` (4 MiB)
  remains the hard backstop against a Core that sends past credit, and the stream still fails rather
  than growing without limit.
- Past Core's own 4 MiB backlog Core drops the queued bytes and repaints. The SDK passes that repaint
  through and does not reconstruct the dropped bytes; that is Core's contract, not an SDK guarantee.
- A stream's channel entry stays registered for the life of the session, as CHANNEL-01 recorded.
- The pinned-Core class skips when `HERDR_CORE_EXECUTABLE` is absent, so a plain `check` counts those
  cases as skipped (29 in the recorded run). The isolated lifecycle run above is the evidence that
  they pass; turning a skipped mandatory case into a failed report job is the CI report job's
  responsibility (`docs/spec/ci.md`), not this class's.
