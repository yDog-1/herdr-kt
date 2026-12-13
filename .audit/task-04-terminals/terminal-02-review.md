# Independent review of TERMINAL-02

Reviewer: a fresh `pstack:poteto-agent` that did not write the change, model `openai/gpt-6.1-sol`,
read-only, on the uncommitted worktree at base `257079e`. It read the diff, both new test classes,
the evidence, the specifications, the pinned wire spec and Core sources, and the App v0.1.21 client.
It changed no file and committed nothing.

## Verdict

Defensible as complete. The negotiation rule matches the pinned v0.1.23 contract in its independent
reading: one frame kind, one direction, both confirmations, false/absent fallback, no dedup, no byte
inspection, and the shared write guard. It reproduced the suite figures and ran the pinned-Core
suite twice, both green, with the Core PID observed and gone after `server stop`. It found no
security, resource, or concurrency defect. No finding blocked the item.

## Findings and disposition

| # | Severity | Finding | Disposition |
| --- | --- | --- | --- |
| 1 | Moderate | The mapping recorded `input.rs::automatic_replies_preserve_the_human_quiet_gate` as class B with "partial" coverage, while `testing.md` sends assertions outside SDK responsibility to class C with a reason, and the progress text said "two cases" where the evidence listed more. | Fixed. That test is now class C with the runner reason spelled out (the quiet timer is Core's, the isolated runner starts the server before the workload, and a `server.restart` would break the runner's PID check). The evidence now enumerates every exclusion with its reason, and the progress item matches. The SDK-relevant half, that Core does not treat automatic input as human, is proven without timing through size and display ownership. |
| 2 | Moderate | The kind-7 / `size_control` discrepancy was recorded only in `.audit`, though `docs/progress/README.md` and `docs/spec/upstream.md` require one file per upstream discrepancy under `docs/decisions/`. | Fixed. `docs/decisions/size-control-vocabulary.md` records the pin, the quoted spec, the App's forward-compatibility reading, the pinned Core's absence of the vocabulary, and the interpretation to follow the pin. |
| 3 | Low | The progress and evidence linked `.audit/task-04-terminals/terminal-02-review.md`, which did not exist. | Fixed. This file is that review, with the full disposition. |
| 4 | Low | The in-band resize test sent `ESC[8;20;90t`, byte-identical to the report Core would inject for that grid, so it could not tell the viewer's report from an injected one. | Fixed. It now sends `ESC[8;21;90t` and asserts the hex computed from the bytes the test itself sends, so an injected `ESC[8;20;90t` cannot pass. |
| 5 | Low | The "zero cells still count as activity" claim was only half asserted: the zero-cell sender was already the size leader. | Fixed. `aZeroCellResizeTakesActivityWithoutChangingTheGrid` makes the zero-cell sender a non-leader first, shows the default background before the resize and its own diagnostics colour after it, while the grid stays at the leader's. That is a before/after control with no timing. |
| 6 | Low | The `writeAutomaticInput` KDoc overclaimed "Core forwards them to the program unchanged" for observing streams and did not say what happens on other streams or after close. | Fixed. The KDoc now names the observer drop, the DATA path for every non-attach stream, the post-close `SessionException`, and that the SDK does not buffer a sequence. |
| 7 | Low | Evidence traceability: the failing combined run logged only a resumed-coroutine line number, the mutation `expected:<80> but was:<100>` text was not in its log, and no artifact recorded the `ChannelRoutingTest` race. | Fixed. `terminal-02-mutation-interop.xml` now keeps the JUnit failure text. `terminal-02-race-overflow.log` and `.xml` keep the pre-fix `SessionException`, which fails deterministically at this head. For the observer race, the evidence quotes the exact JUnit message and states plainly that the pre-fix test does not reproduce it in isolation or in a later combined run (`terminal-02-race-observer.log`, `-combined.log`), so the fix is structural, not a hidden wait. |
| 8 | Low | `ChannelRoutingTest::endsAStreamThatOutgrowsItsBuffer` lost its only check that the accepted first frame is kept; the test is also outside TERMINAL-02. | Fixed. It now asserts `bufferedByteCount == 3` after the failure, so the accepted frame's queued state is recorded. The evidence and the progress item say why the test was touched. |
| 9 | Nit | The new "unknown kind is ignored" comment had no test for a stream channel. | Fixed. `TerminalFrameRoutingTest::ignoresViewerToCoreKindsOnAStreamChannel` sends kind 6 and kind 99 on a registered stream and requires the next paint. |
| 10 | Nit | A misleading comment ("Human DATA from the other viewer") and an unused-expression warning in the new test file. | Fixed. The comment names the leading viewer, and the `when` branch no longer produces the warning. |

## What the reviewer verified by running

`./gradlew check` (green, `rpcCodegenTest` 45 OK, `verifyRpcContracts`), `jvmTest --rerun-tasks` at
the reviewed head (232 tests, 35 skipped, 0 failed, matching the figures recorded then), the pinned
Core suite twice (16 tests, 0 skipped, 0 failures, PID observed and gone after `server stop`), and
five consecutive reruns of the routing and automatic-input classes with no failure. It could not
produce a flaky run, and it read the archived XMLs to confirm the earlier run counts.

## What the reviewer accepted without running

The mutation runs, which need edits it was told not to make; the multi-hop relay behaviour, which
needs a second machine; and whether the pre-change failures were exactly the assertions the author
described, which is what finding 7 asked to be recorded.

## Work done after the review

The review's findings were fixed in the same unit of work. The tests grew from 6 to 10 interop cases
and from 6 to 6 unit cases plus a 13th routing case; the evidence and the progress item were rewritten
to match; a decisions file was added. The re-verified figures are in `terminal-02.md`: three
consecutive green isolated runs (`terminal-02-interop-r1/r2/r3.log`) and 237 tests, 39 skipped, 0
failed under `check` (`terminal-02-full-check.log`).
