# Independent EVENT-01 review of the fix delta

Reviewer: `pstack:poteto-agent`, `openai/gpt-6.1-sol`, read-only; completed 2026-12-13 UTC.
Verdict at that head: **not ready**, on two prose defects only. No functional defect, and both required
runs green at that head: `./gradlew check` exit 0 (its `rpcCodegenTest` ran 45 tests), and the
isolated pinned-Core run exit 0 with 3 tests, 0 skipped, 0 failures, the heartbeat case taking 15.033 s
against the real binary, the runner printing `observing server.status PID 668144` and
`server.status PID exited after server stop`.

Every finding of [review.md](review.md) and [review-2.md](review-2.md) was closed at that head:

| Finding | Deciding evidence |
| --- | --- |
| review 1, plain heartbeat floor | `EventSubscription` raises the floor only when `closeAction != null`; Core `server.rs` `plain_events` can select a tick carrying a queued event's sequence |
| review 1, decoder strictness | `EventJsonFields` rejects quoted booleans and absence; the decoder requires all four end facts, `status_ms` optional nullable, `turn.state` required nullable |
| review 1, unknown notifications | absent and array params kept, opaque `seq` read as null, and no floor change |
| review 1, variant coverage | one exact test per pinned type, 12 terminal types plus `doc` |
| review 1, remaining items | plain `channel:null` and absent channel, framed reply must name a channel, UTF-8 credit across 256 KiB, KDoc narrowed |
| review-2 D1 | `TerminalEventNotification` has no `machine`; only `DocEvent` and `UnknownEvent` keep it; Core `events.rs` `deliver` builds `{type, terminal, data}` |
| review-2 D2 | the KDoc now states the framed credit bound and the plain queue bound, both matching `HerdrSession` |
| review-2 D3 | the audit README row matches the decoder, explicit `params: null` rejected |
| review-2 D4 | the oversized line is wrapped in `SessionException`, with `oversized-line-red.log` showing the predicted `JsonLineException` disagreement |

New findings:

- **D5 (blocking, prose).** `CreatedEvent`'s KDoc said "recorded for the first time". Core sends
  `created` again for a terminal that already exists here when a machine reconnects and the record
  changed (`remote.rs` `mirror_replace`, `rename_mirror`), and `schema/README.md` says to replace the
  record. A caller trusting the KDoc would add a duplicate.
- **D6 (non-blocking, prose).** The root README said "all 36 pinned methods" and listed 35: the list
  omitted `terminal.attach`, which the base list also omitted.

Bookkeeping it flagged: this file was cited before it existed, `docs/progress/04-events.md` still
described the review as open, and `review.md` still ended "Findings 2-5 remain open".

D5 and D6 are fixed, and the stale pointers are corrected. The source after these edits differs from
the reviewed head only in KDoc and Markdown, and `./gradlew check` is green on it.
