# Independent EVENT-01 review

Reviewer: `pstack:poteto-agent`, `openai/gpt-6.2-sol`, read-only; completed 2026-12-13 UTC.
Verdict: **not ready**. The reviewer ran `gradlew check`, `detekt ktlintCheck`, and the
isolated Core interop tests; the Core PID exited.

1. Fixed after review: a plain-mode heartbeat can precede an already queued event at the same
   sequence. The subscription no longer advances its event floor on plain heartbeats. The regression
   failed before the fix (`plain-heartbeat-red.log`) and passes after it (`plain-heartbeat-green.log`).
   This fix has not yet been independently re-reviewed. Core `server.rs:295–325`.
2. Must fix: known event decoder accepts quoted booleans, absent required fields, and missing
   foreground/removed data. Preserve explicit null, and keep `status_ms` optional for older peers.
3. Must fix: unknown notification methods reject absent/array params and their `seq` may incorrectly
   advance the event floor, discarding events.
4. Must fix: sample tests do not require exact variants for every type. There are 12 terminal types
   plus doc, not 13 terminal types plus doc.
5. Should fix: test plain `channel:null`, reject missing framed channel, and verify multi-byte credit
   and progress beyond the initial window. Narrow KDoc claims.

Framed channel data before the subscribe reply is not possible on pinned Core: the subscribe
handler does not suspend before the single-threaded server enqueues the control reply; the outbox
prioritizes control frames. Source: Core `api.rs:580–614`, `server.rs:72,396–405`, `wire.rs:309–324`.

Findings 2–5 remain open at this head. Status: [review-2.md](review-2.md) closed findings 1 to 4 and
raised D1 to D4, [review-3.md](review-3.md) closed D1 to D4 and raised D5 and D6, and all six are fixed
in the working tree. This file is kept as the first review's own text.
