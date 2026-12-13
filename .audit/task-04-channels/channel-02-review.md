# Independent review of CHANNEL-02

Reviewer: a fresh `pstack:poteto-agent` that did not write the change, model `openai/gpt-6.2-sol`,
read-only. It read the diff, both new test classes, the specs, the pinned Core sources
(`wire.rs`, `server.rs`, `attach.rs`, `viewers.rs`, `tests/m2.rs`), the pinned wire-contract
inventory, and ran the unit suite plus the pinned-Core class against the official `hc 0.1.23`
binary. Mutations ran only in its own `/tmp` copy.

Verdict at that head: the change meets the goal, with no correctness defect found. Fix the stale doc
lines and the cancellation nuance in `receive` before landing.

## Findings and disposition

| # | Sev | Finding | Disposition |
| --- | --- | --- | --- |
| 1 | Low | Stale docs contradict the new record: `04-terminals.md` says credit accounting is still absent, and CHANNEL-01's Open note in `04-channels.md` says this session never grants credit, three lines above the `[x]` CHANNEL-02 entry. | Fixed in `04-channels.md`: CHANNEL-02 now says both notes describe the state before this item and are superseded by it. CHANNEL-01's text stays as the kickoff requires, and `04-terminals.md` is another task's record, so it is named rather than edited. |
| 2 | Low | `04-events.md` attributes the per-frame CREDIT to the subscription; the stream sends it now. | No edit. The sentence describes behavior, and the behavior is unchanged: the subscription still credits one frame per event frame it reads, through the stream. |
| 3 | Low | `receive()` consumes the event, then suspends on a session-wide write. A cancel in that window drops the already-debited frame, and `writeChannelFrame` treats `CancellationException` as a write failure, so a reader leaving tears down the whole session. | Fixed. `creditChannel` writes under `withContext(NonCancellable)`, so a half-written frame cannot happen and a cancelled reader cannot kill the session; `receive`'s KDoc says it writes. New case `keepsTheSessionAliveWhenACallerCancelsMidCredit` holds the write, cancels the read, and requires the credit to land and `server.status` to answer; with the guard removed it fails with `SessionException: Channel write failed`. |
| 4 | Low | The unit test pinned one CREDIT frame per event, so a correct batched implementation would fail. | Fixed. The case is now `creditsExactlyTheBytesTheCallerReads` and asserts the accounting invariant (cumulative credited bytes equal cumulative consumed bytes, one little-endian u32 per frame, stream's channel, nothing credited before a read). |
| 5 | Info | The pinned-Core class skips without `HERDR_CORE_EXECUTABLE`, so a plain `check` counts those cases as skipped, and the CI report job must fail skipped required cases. | Recorded, not changed. Inherited from every pinned-Core class in the repo; the isolated lifecycle run is the evidence they pass, and the report job is `docs/spec/ci.md`'s responsibility. |

## What the reviewer verified by running

`ChannelCreditTest` 5/5, `ChannelRoutingTest` 15/15, `EventSubscriptionTest` 17/17, and
`ChannelCreditCoreInteropTest` 2/2 with 0 skipped against the real binary. In a `/tmp` copy with the
credit line disabled, 3 of the 5 unit cases failed, matching this folder's audit. In another copy
with credit sent twice per event, `EventSubscriptionTest` failed 1 of 17, so the double-credit hazard
this change removes is covered by an existing test.

## What the reviewer verified by reading

Credit is granted exactly once per consumed byte, on the stream's own channel, client to Core, as a
4-byte little-endian count, only for `ChannelEvent.Data`, never for RESIZE or CLOSE; the only
`creditChannel` call site is `ChannelStream.receive` and the old path is gone. No deadlock or
reorder: the stream lock is held only for an O(1) dequeue, the write happens outside it, and
`writeLock -> stateLock` is unchanged. The bound holds: Core never sends past credit, so an unread
stream settles at exactly 256 KiB, measured twice 200 ms apart. The pinned tests are behavior-level,
deadline-bounded, and deterministic (FIFO scripted transport plus a round-trip barrier; the flood is
gated behind a preceding `read line`), and the recorded green, the reviewer's green, and the mutation
runs agree.

## Second round: confirmation at the fixed head

The same reviewer re-read the tree after the fix round (still read-only, mutations only in `/tmp`
copies). Verdict: the fix round is sound. It confirmed that (a) the `NonCancellable` guard stops a
cancelled read from tearing the session down and that the new case is the only one that fails when the
guard is removed; (c) the doc supersession is honest and no other task's file was edited; (d) no new
defect, with the doc counts matching the tree. It partly refuted (b) and added one Info item:

| # | Sev | Finding | Disposition |
| --- | --- | --- | --- |
| 6 | Low | The accounting test checked the total only after all three reads, so an implementation that credited 258 plus the 18 still-buffered bytes first, then nothing, passed 6/6. | Fixed. The case now asserts a prefix invariant after every read (credited bytes may not run ahead of the bytes the caller took) as well as the final total, which admits batching and rejects crediting buffered bytes early. |
| 7 | Info | With `NonCancellable` the credit write has no deadline, so a Core that never drains can pin a cancelled caller forever. | Fixed. The write is now also bounded by the session request timeout, and `givesUpOnACreditWriteThatCannotComplete` holds a write under a 100 ms timeout and requires the read to finish and the session to close. With only the deadline removed, that case fails at its own 2 s deadline (`channel-02-mutation-unbounded-credit.log`). |

The delta after this round is those two changes, each proven by its own mutation run; no further
review round was requested for them.

## What the reviewer accepted

A malformed or missing credit is not a client-side validation target, because the pinned Core sends
CREDIT toward a client only when relaying to a peer Core, so ignoring an incoming CREDIT is right.
`maxBufferedStreamBytes` staying at Core's 4 MiB backlog threshold is a sane, rarely reached backstop.
