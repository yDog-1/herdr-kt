# Independent EVENT-01 re-review

Reviewer: `pstack:poteto-agent`, `openai/gpt-6-astra`, read-only; completed 2026-12-13 UTC.
Verdict at that head: **not ready**, on documentation plus one error-type defect. No functional
defect: `./gradlew check` green (209 jvm tests, 27 skipped), isolated pinned-Core run green
(3 tests, 0 failures, `server.status` PID exited after `server stop`).

Disposition of [review.md](review.md):

1. Closed. `EventSubscription.kt` raises the floor only when `closeAction != null`, the framed case.
   Grounded at Core `server.rs:296-314`, where `plain_events` can select a heartbeat at the sequence
   a queued event already carries. Plain case proven by `EventSubscriptionTest`; framed case too.
2. Closed. Quoted booleans fail at `EventJsonFields.kt`; absent required fields fail in
   `EventNotificationDecoder.kt`; explicit null stays null; `status_ms` stays optional. Red is real:
   `event-decoder-red.log` shows 11 of 29 failing against the untouched decoder.
3. Closed as written. Absent and array params are kept; unknown notifications no longer touch the
   floor. Residual noted, not a defect: explicit `"params": null` on an unknown method is rejected.
4. Closed. One exact-variant test per pinned type, 12 terminal types plus `doc`.
5. Open on one of its four items: the three tests pass, "narrow KDoc claims" was not done and the
   surviving claims were wrong (D1, D2).

New findings:

- **D1 (blocking).** `TerminalEventNotification.machine` claimed a per-machine core. Core never sets
  `machine` on a terminal event (`events.rs` `deliver` builds `{type, terminal, data}`; only
  `doc_event` adds it, and `remote.rs` routes mirrored terminal events through `deliver`). The field
  was always null at the pin; the address prefix `rohan/t7` carries the machine.
- **D2 (doc).** The `EventSubscription` KDoc claimed a caller that stops receiving leaves events
  buffered under the session's channel budget. True on the framed path, false in plain mode, where
  the session's 64-notification queue fails the session when it fills.
- **D3 (evidence doc).** The audit README said an unknown method keeps "absent, null, array" params;
  explicit `null` is rejected.
- **D4 (minor, inferred).** A single event line over `SessionLimits.jsonLine.maxLineBytes` escaped
  `receive()` as `JsonLineException`, not the documented `SessionException`, and left the codec
  poisoned. The realistic trigger is a `missed` snapshot over the limit.

Bookkeeping it flagged: this file was missing while the audit README cited it, and `todo.md` still
listed the decoder work as open.

Fixes and their evidence are recorded in [README.md](README.md); [review-3.md](review-3.md) is the
review of the diff after these fixes.
