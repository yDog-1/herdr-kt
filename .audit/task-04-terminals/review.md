# Independent review of TERMINAL-01

Reviewer: a fresh `pstack:poteto-agent` that did not write the change, model `openai/gpt-6.1-sol`,
read-only. It read the diff, the change evidence, the pinned wire spec and Core sources, ran the unit
suite plus `detekt`/`ktlintCheck`, ran `rpcCodegenTest`/`verifyRpcContracts` under `nix develop`, and
re-ran the pinned-Core interop suite once in a fresh isolated tree. It changed no file.

## Findings and disposition

| # | Finding | Disposition |
| --- | --- | --- |
| 1 | The checklist linked `review.md`, and the evidence listed it, but the file did not exist yet. | Fixed. This file is that review, and the evidence links it. |
| 2 | `docs/progress/04-channels.md` still claims the `resize_notifications` opt-in is refused with `UnsupportedRpcFeatureException`, lists a `ChannelRoutingTest` refusal case, and counts 16 cases there instead of 15. | Reported, not edited. That checklist belongs to task/04-channels, and the project rule is one writer per checklist. The stale sentences and the correction are recorded in `README.md` under follow-ups and in the TERMINAL-01 checklist note. |
| 3 | Three interop assertions were tautological: the message asserted the same needle the read had just waited for. | Fixed. The test programs print `\|ready\|` and `\|got:typed\|`, and the reads use those delimiters with no follow-up assertion, so the read cannot pass on pty echo. The cell-size assertion was dropped for the same reason; the three color assertions stay because the needle does not imply them. |
| 4 | `acceptsTheResizeOptInAndRoutesTheGrid` only checked that `terminal.attach` was sent, not that it carried `resize_notifications: true`. | Fixed. The test captures the request params and asserts the emitted `resize_notifications` is `true`. |
| 5 | The byte-budget test claimed to prove RESIZE is not charged, but the check only applies to DATA. | Fixed. After the buffered DATA is read, the test sends one more byte and requires it to arrive; a RESIZE counted against the budget would leave the stream over budget and fail. A new case also proves a DATA frame larger than the budget still arrives behind a queued RESIZE. |
| 6 | `receive()` and the class KDoc still described data-only delivery. | Fixed. Both now name `ChannelEvent.Resize` and the ordered queue. |
| 7 | `resize()` KDoc claimed it always takes size ownership and that zero cells are ignored. On an observe stream it is a no-op, and zero cells still count as activity. | Fixed. The KDoc names both cases from the pinned `touch` implementation. |
| 8 | The attach reply's `resize_notifications` flag was surfaced but never explained, and `ChannelEvent.Resize` did not say it arrives only after that confirmation. | Fixed. `ChannelEvent.Resize` documents the confirmed-flag dependency, the missing replacement paints when false, and the ordering duty. The generated field stays undecorated because its KDoc would have to come from the schema. |
| 9 | `Display.cell` is a free list, but the schema pins exactly two values, and Core drops a malformed frame silently. | Fixed at the SDK boundary. `displayFacts` requires a pair when a cell is supplied, with a test for one and three values. Colors stay unvalidated because the schema constrains only their type and Core ignores a malformed one. |
| 10 | Once a RESIZE was queued, the "one frame is always accepted" guarantee no longer held for a DATA frame larger than the budget. | Fixed. The overflow guard now tests buffered bytes rather than queue emptiness, so a queued zero-byte RESIZE cannot reject the first DATA frame. Covered by the new larger-frame test. |
| 11 | The evidence claimed FACTS "changed" the answers, but the probe had no before/after control. | Fixed in the evidence. The probe's current run supplies the facts and the program reads back exactly them, while an earlier run with no facts shows the defaults (`rgb:ffff/ffff/ffff`, `rgb:2828/2c2c/3434`, cell 20x10), so the match cannot come from the defaults. The wording now says that. |
| 12 | `README.md` and `docs/progress/03-typed-rpc.md` already claimed `terminal.attach` was unbound and refused, which stopped being true at `f5f8a4f`. | Pre-existing and outside this checklist. Recorded under follow-ups; not edited. |

## What the reviewer verified by running

The unit suite with `detekt` and `ktlintCheck` at the reviewed head (160 tests, 24 skipped, 0
failures; 10 of them in `TerminalFrameRoutingTest` and 15 in `ChannelRoutingTest`), the generator tests
and `verifyRpcContracts` under `nix develop`, and one full pinned-Core interop run in a fresh isolated
tree (4 TERMINAL-01 tests, 0 skipped, 0 failures, so they ran rather than skipped).

## What the reviewer accepted without running

The recorded Red runs, which need an edit it was told not to make, and the honesty of the FACTS
evidence before it was reworded. It also noted that the `[x]` rests on the isolated runner, because
`./gradlew check` skips the pinned-Core cases by design.
