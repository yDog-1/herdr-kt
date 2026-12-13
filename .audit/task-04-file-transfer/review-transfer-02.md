# TRANSFER-02 independent review

Reviewer: `pstack:poteto-agent`, model `openai/gpt-6.2-sol` (a different family from the author's
`deepseek/deepseek-v4.1-flash-1017`), read-only, no Gradle run. Basis: the uncommitted diff at `a759a31`,
the specs, the pinned Core sources under `/tmp/herdr-core-0123.lBR8Ku/src` at `d2148434`, and the audit
logs. Verdict: no blocker, "strictly better than its base", three should-fix findings on coverage and
evidence honesty, one on doc accuracy, and one unresolved leak path. Every finding below was acted on
and the affected checks were rerun against the final source (SHA-256 `1f8f5600a471d1c004200f7e7f5ab61a377ab882fa17bba5cac753e50ea295c3`).

## Findings and disposition

| # | Severity | Finding | Disposition |
| --- | --- | --- | --- |
| 1 | should-fix | A cancel or timeout during the `put_begin` await left a Core part un-aborted, because `beginTransfer` ran outside the abort guard. `callInternal` drops the pending reply on caller cancellation and wraps a post-write timeout as an unknown outcome, and Core keeps the part until the connection, terminal, or an abort removes it. Core's `begin_read`/`puts_pending` note is the remedy: an overtaking abort makes the pending begin refuse and remove its part. | Fixed. `putFile` now wraps the begin and sends the abort whenever the begin's outcome is unknown (`RpcOutcomeUnknownException` or `CancellationException`). A begin Core answered with a refusal, or with another handle, still sends no abort, because Core holds no part under the requested handle then. New unit case `abortsWhenTheCallerIsCancelledBeforeTheBeginAnswers` holds the wire sequence and the aborted handle; mutation `m13` (the two conditions made mutually exclusive) fails it. The KDoc and README name the case and the no-op cost (an abort for an unbegun handle is a result, not an error, and is not counted toward the early-abort limit). |
| 2 | should-fix | The mapping for `puts_given_up_before_their_begin_ran_keep_no_slot` claimed class B, but the SDK test covers only part removal and handle reuse, not the 20-way race or the 16-slot accounting. | Fixed. The row is now `C, part-removal B` and states that the begin+abort race is sent by the SDK and held at the wire level by `FileTransferTest.abortsWhenTheCallerIsCancelledBeforeTheBeginAnswers`, while the part removal is Core's own `begin_read`/`puts_pending` behavior and the slot accounting has no SDK acceptance requirement. |
| 3 | should-fix | `tests/put.rs::a_file_lands_beside_the_terminal_keeps_its_name_and_goes_with_it` had no mapping row, which also hid that the pinned test asserts a `-2` suffix, removal with the terminal, and the 8 MiB + 1 refusal. | Fixed. The row is added as class A and names the covered assertions and the two excluded ones. Two of the three uncovered assertions are now covered too: `aPutNameStaysBesideItsTerminal` also puts a taken name twice (asserting `shot-2.png` and both contents) and kills and removes the terminal (asserting the files go with it). The 8 MiB + 1 refusal stays mapped to TRANSFER-01. |
| 4 | should-fix | The documented suppression of a failed abort on the original failure had no test: every stub answered `terminal.put_abort` with `{}`, and no mutation covered the suppression. | Fixed. New unit case `suppressesAFailedAbortOnTheOriginalFailure` answers the abort with a `not_found` RPC error and asserts the original `FileTransferException` keeps its message with the `RpcException` suppressed. Mutation `m14` (the abort failure rethrown) fails it. |
| 5 | should-fix | `writeFile`'s KDoc said "a write lands only where the request names", which is wrong through a symlink: Core resolves the path through links and writes at the target. | Fixed. The KDoc now reads "The SDK never joins, normalizes, or relocates the path; Core resolves it, and follows a symlink to its target, so a write lands where the request names or at that link's target." The interop swap-in test already asserts the link behavior. |
| 6 | note | `aPutThatMeetsAFinishedTerminalLeavesNoPart` accepts `finished` or `not_found`, while the README and checklist reported a single outcome. | Fixed in both texts: the put fails as `finished`, or `not_found` once Core has dropped the transfer, and either means the terminal went. |
| 7 | note | "Each fails its named test and nothing else" overstated a harness that runs one filtered test per mutation. | Fixed. The README says each mutation is run with a `--tests` filter for its named test, so each log shows that one test failing. The claims are now exactly what the logs show. |
| 8 | note | `m12` failed with `NoSuchElementException` rather than a value mismatch, because `params.text("cwd")` throws on an omitted key. | Fixed. Both cwd assertions read the field defensively, so `m12` now fails on the comparison (AssertionError at the cwd assertion). |
| 9 | note | `full-check-02.log` does not contain the test counts the README cites. | Fixed. The README names the JUnit XML under `build/test-results/jvmTest` as the count source and states the totals from it (268 tests, 54 skipped, 0 failures for the final source). |
| 10 | note | "Or a contradicted begin echo, sends no abort: nothing was begun" was inaccurate: a mismatched echo means Core began a part under the echoed handle. | Fixed. The text now says Core holds no part under the requested handle in that case, which is why no abort is sent there. Unreachable with the pinned Core, which echoes the requested handle. |
| 11 | note | The abort's `NonCancellable` window is bounded only by the 30 s session request timeout, and no test asserts the bound. | Recorded. The KDoc now states the bound. Not asserted by a test, and stated as accepted: asserting it needs a Core that stops reading, which is a harness of its own and adds nothing to the contract. |
| 12 | note | The path-not-rewritten and "runs nothing" assertions have no mutation behind them. | Recorded in the README: the SDK holds no path arithmetic and no run or exec call, so there is no SDK code to mutate, and those assertions are pinned by the source plus the interop cases. |
| 13 | note | The cited `review-transfer-02.md` held no findings when the README was written. | Fixed: this file. |

## What the reviewer confirmed

- The abort is guarded by a successful begin, so a refused begin, a plain session, or an oversized
  payload sends nothing; every failure after the begin goes through the abort, including a contradicted
  finish size; `NonCancellable` and the begun handle are each pinned by a mutation; and the caller still
  receives its cancellation with the connection usable.
- The tests are behavioral: the observable is the request sequence, the abort's handle, the exception
  type, and real-Core state read through Core's own `sh`, `find`, `machine.exec`, and `sha256sum`, so an
  internals change does not break them.
- Green and mutation logs shared one source identity with the final file, and the seven pinned SHAs in
  the README match the checkout byte for byte.
- The path and execution claims match `files.rs` (`resolve`, the 8 MiB write bound, `text_of`'s regular
  file, 64 MiB, and UTF-8 refusals, `swap_in`'s link and mode behavior) and `run.rs` (`argv` and `line`
  together is `invalid_params`).
- No production scope creep: one function pair plus KDoc in one file, and `PinnedCoreAttach` keeps
  `requireIsolatedRun()` on both paths. TRANSFER-01's success path and pre-request refusals are intact.

## Checks after the fixes

`verify-transfer-02.sh` reran every check against the final source: `FileTransferTest` 16 tests, 0
skipped, 0 failures; the isolated pinned-Core run 31 tests (16 unit plus 15 interop), 0 skipped, 0
failures, Core PID observed to exit; six unit mutations and one real-Core mutation, each failing only
its named test; `./gradlew check` BUILD SUCCESSFUL with 268 tests, 54 skipped, 0 failures from the JUnit
XML. Logs: `unit-green-02.log`, `interop-green-02.log`, `mutation-*.log`, `full-check-02.log`.
