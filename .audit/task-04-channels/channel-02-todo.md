# CHANNEL-02 task checklist

Scope: credit and flow control under load, bounded memory for a slow consumer, progress of
unrelated RPCs. CHANNEL-01 records stay as they are.

Goal: an attach stream that is being read must not stop at Core's initial 256 KiB window, a caller
that stops reading must leave memory bounded, and channel 0 must keep answering meanwhile.

- [x] Trace the subsystem: ChannelStream, HerdrSession frame routing, pinned Core `wire.rs`,
      `server.rs`, `attach.rs`, `tests/m2.rs`, the pinned wire contract, and EVENT-01's event-channel
      credit path.
- [x] Design: the stream owns its credit because it owns consumption (see "Design" below).
- [x] Red: unit tests for credit per consumed frame, per-channel isolation, no credit for buffered
      data, grid announcements, or a closed channel, and channel 0 progress while stalled.
- [x] Red: record the failing run (`channel-02-red.log`, 3 of 5 fail).
- [x] Green: grant credit from `ChannelStream.receive()`, delete the duplicate event-channel credit.
- [x] Red then Green on the pinned Core: 1 MiB flood with a reading caller, and a stalled caller with
      a bounded buffer and a channel-0 call that still answers.
- [x] Mutation check: the pinned-Core flood test fails with credit disabled
      (`channel-02-mutation-no-credit.log`).
- [x] Full `./gradlew check` (`channel-02-full-check.log`).
- [x] Independent review by a model that did not write the change (5 findings, all fixed, recorded,
      or dispositioned; see `channel-02-review.md`).
- [x] Evidence logs and `docs/progress/04-channels.md` CHANNEL-02 update.
- [x] Confirm the fix round with the same reviewer at the new head (confirmed; it also found a
      wrong-credit gap and an unbounded credit write, both fixed with their own mutation logs).
- [ ] skip: commit (the kickoff forbids committing).

## Design

Data shape: `ChannelStream` is the one place a caller takes stream bytes, so it is the one place
credit is granted. Every `ChannelEvent.Data` handed to the caller by `receive()` sends exactly one
CREDIT frame on that channel carrying the event's byte count as a little-endian u32. No ledger, no
batching, no counter: one read, one frame, matching the pinned Core's own client
(`crates/herdr-core/src/attach.rs`).

State transitions:

| State | Credit | Core |
| --- | --- | --- |
| open, reading | one CREDIT per frame handed over | window refills, output flows past 256 KiB |
| open, caller stopped | none | stops at the initial 256 KiB window; client buffer bounded |
| closed by either side | none | channel is gone; a late CREDIT would be a no-op |

Rejected alternatives:

- Credit on arrival instead of consumption: the client buffer becomes the only bound, so a stalled
  caller fills the 4 MiB budget and the stream fails. Consumption is what the wire contract means.
- A separate credit ledger type: one caller, one rule, no state to model. Laziness Protocol.
- Keeping EVENT-01's credit in `ChannelNotificationSource`: two credit paths on one channel would
  double Core's window and break the bound. The stream takes it over and the events layer drops it.

The credit frame is written under `NonCancellable`: `receive()` now writes, and a caller cancelled
mid-frame would otherwise half-write a frame and tear the session down. An interrupted frame must not
happen, and a reader that leaves must not take other channels with it.

Bound: a caller that stops reading grants nothing, so Core cannot have more than its pinned initial
window (256 KiB) in flight. `SessionLimits.maxBufferedStreamBytes` (4 MiB) stays as the hard backstop
against a Core that sends past credit.
