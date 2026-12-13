# TRANSFER-02 evidence

Goal: verify cancellation, mid-transfer errors, channel cleanup, and the file path and execution
restrictions of the pinned file transfer contract, and make the TRANSFER-01 upload path give up a
begun transfer so Core removes its part. Base: `a759a31`. TRANSFER-01 stays as it was.

## Pinned sources

| Source | Path | SHA-256 |
| --- | --- | --- |
| OpenRPC schema (36 methods, version 1.3.2, Core 0.1.23) | `schema/hc.openrpc.json` | `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8` |
| `put` limits, part naming, `sweep`, `publish` | `crates/herdr-core/src/put.rs` at `d2148434` | `4bac1f7f14a0ca6c078d0c39b040177f458f5cad00afd3a52843d6d491afabbb` |
| `terminal.put_abort`, `begin`, `chunk`, `finish`, `begin_read`, `drop_transfer`, `forget_puts` | `crates/herdr-core/src/api/put.rs` at `d2148434` | `186ec3eb76b07a30e282269cbe3759801d3a2247b2852f2bbffd9d25d1d960b0` |
| `file.read`/`write`/`edit` path, text, and swap rules | `crates/herdr-core/src/files.rs` at `d2148434` | `7039f759a5a27e7560c4ebea2a0c97e8b1808457603773e4e88852af80d7d638` |
| Official put tests | `crates/herdr-core/tests/put.rs` at `d2148434` | `e14104f97d35ee0b53963e21e1c3aee28ebf0de8df7f80c793a581facd469b18` |
| Official file tests | `crates/herdr-core/tests/files.rs` at `d2148434` | `ec52c9da60cc8d2b920a79573b611aafd2cbd271f6f6884489c9ab279937e222` |
| `terminal.run` start and validation | `crates/herdr-core/src/api/run.rs` at `d2148434` | `f398f02304ee6bed9a301fcfc838b4aa20576798128a4af51b4c941168c777bc` |

Retrieved from `https://raw.githubusercontent.com/herdrdev/herdr-core/d21484342a1431b018f41e753b328ad049983649/...`
on 2026-12-13 UTC, byte-identical (`sha256sum`) to the checkout read here under
`/tmp/herdr-core-0123.lBR8Ku/src`. Runtime: official Linux x86_64 asset
`/tmp/herdr-core-official-0123.V2SilE/herdr-core`, SHA-256
`10efdba04b80f46be9c13a68fc28f9293084456f778f60c49f1ed0e4e6eedbee`, reporting `hc 0.1.23`.

## The change

`src/commonMain/kotlin/dev/herdr/sdk/session/FileTransfer.kt` (one file, plus tests):

- `putFile` gives up a begun transfer when anything after the begin fails or the caller is cancelled.
  `completeTransfer` wraps the piece loop and the finish, and `abandonTransfer` sends the generated
  `TerminalPutAbortRpc.putAbort` for the same handle under `NonCancellable`, because a caller that
  walked away is the case it exists for. A failed abort is suppressed on the original failure, so the
  reason the upload ended stays the one reported. Nothing is retried.
- A begin whose own outcome is unknown is given up too: a cancelled caller, or a `put_begin` request
  left unanswered after it was written (`RpcOutcomeUnknownException`). Core may already hold the part,
  and its `begin_read`/`puts_pending` note is exactly what an overtaking abort resolves, so the abort
  either drops the begun part or makes the pending begin refuse and remove its own. A begin Core
  answered with a refusal, or with another handle than the one asked for, sends no abort: Core holds no
  part under the requested handle then.
- `writeFile` still passes the path and `cwd` out verbatim. Its KDoc now states that the SDK never
  joins, normalizes, or relocates the path (Core resolves it and follows a symlink to its target) and
  never runs what it wrote. `FileTransferException` and `putFile` KDoc describe the abort, the
  `NonCancellable` window bounded by the session request timeout, and the explicit
  `TerminalPutAbortRpc` path for a caller that holds only a handle.
- No new public function. Giving up a transfer a caller holds only by handle is the generated
  `TerminalPutAbortRpc`, which already has its binding test and pinned-Core test.
- Final source SHA-256: `1f8f5600a471d1c004200f7e7f5ab61a377ab882fa17bba5cac753e50ea295c3`, snapshot
  `FileTransfer.kt.green-02`.

## Evidence

- `unit-red-02.log`, `unit-red-02.xml` - Red on the TRANSFER-01 helper: 14 `FileTransferTest` cases ran,
  3 failed, each on the missing abort request. `abortsItsBegunTransferWhenTheCallerIsCancelled` and
  `failsWhenCoreAcknowledgesFewerBytesThanSentAndAbortsThePart` expected
  `[terminal.put_begin, terminal.put_chunk, terminal.put_abort]` and saw only the first two;
  `failsWhenTheFinishedPutReportsAnotherSize` saw no abort after the finish. The two cases added for the
  begin-await hole (`abortsWhenTheCallerIsCancelledBeforeTheBeginAnswers`,
  `suppressesAFailedAbortOnTheOriginalFailure`) have their Red as mutations `m13` and `m14` below, which
  are the same source without the guard each covers.
- `unit-green-02.log`, `unit-green-02.xml` - `FileTransferTest`, 16 tests, 0 skipped, 0 failures after the
  change and the review fixes. The abort cases are a short piece acknowledgement, a cancelled caller
  waiting on a piece, and a cancelled caller waiting on the begin reply, each sending
  `terminal.put_begin` … `terminal.put_abort` for the handle begun, with the cancelled wait leaving the
  connection open; a Core `invalid_params` begin sends no abort; a failed abort is suppressed on the
  original `FileTransferException`; and a write passes a relative path with its `cwd` and an absolute
  path unchanged while sending no `terminal.run` or `machine.exec`.
- `interop-green-02.log`, `interop-green-02.xml`, `unit-green-02.xml` - the isolated pinned-Core run:
  `FileTransferCoreInteropTest` 15 tests and `FileTransferTest` 16 tests, 0 skipped, 0 failures, and the
  runner printed the `server.status` PID and confirmed it exited after `server stop`. Isolation: fresh
  `HC_SESSION=build03-<32 hex>`, HOME and XDG_RUNTIME/STATE/CONFIG/CACHE/DATA under a new
  `herdr-build-03-*` root, `GRADLE_USER_HOME` inside that root, `TMPDIR=/tmp`, workload in its own PID
  namespace with a 900 s deadline.
  - `aCancelledPutAbortsItsPartAndKeepsTheConnection` - a transport that delays every read slows an
    8 MiB put; the test waits for the part to appear, cancels the caller, then watches the part
    disappear within 10 s while the connection keeps working and a later put lands with its `sha256sum`
    checked through `machine.exec`.
  - `aPutThatMeetsAFinishedTerminalLeavesNoPart` - the terminal is killed between pieces; the put fails
    as `RpcException` `finished`, or `not_found` if Core had already dropped the transfer, and no part
    is left. Either outcome means the terminal went.
  - `anAbortedPutRemovesItsPartAndFreesItsHandle` - explicit `TerminalPutAbortRpc`: a bad handle is
    `invalid_params`, the part goes, a later piece is `not_found`, and the same handle can be begun
    again, so nothing held it. Aborting a handle nobody began is a no-op result.
  - `aClosedConnectionRemovesItsPart` - a second session begins and pieces a put, then closes; the part
    goes within the deadline and the handle is free on another connection.
  - `aPutNameStaysBesideItsTerminal` - `../../escape.bin` lands as `/escape.bin` inside the terminal's
    `files` folder; `find` over the whole state home reports exactly that one path; an absolute name is
    reduced to its basename and nothing is written at the name given; a taken name is kept with a `-2`
    suffix; and the files go when the terminal is killed and removed.
  - `filePathsFollowCwdAndAbsolutePaths` - a relative path lands under `cwd`, `file.read` and
    `file.edit` follow the same rule, an absolute path is taken as is whatever `cwd` says, and folders
    are made.
  - `fileReadsRefuseWhatCouldBlockOrNeverEnd` - missing is `not_found`, a fifo and a 65 MiB file are
    `invalid_params`, bytes that are not UTF-8 are `not_text`.
  - `aWriteSwapsTheFileInWholeAndKeepsWhatItWas` - a write goes through a symlink to its target, the
    link stays a link, an existing file keeps `rwxr-x---`, a dangling link is made where it points, and
    no dot-named temporary file is left.
  - `transferredBytesAreNeverExecuted` - a `#!/bin/sh` body that would `touch` a marker is written and
    put; after a bounded 500 ms settle the marker is still absent and Core's own `sh` confirms it. A
    deliberate `terminal.run` with the same `argv` does make the marker, and a run that gives both
    `argv` and `line` is `invalid_params`.
- `mutation-*.log` - six unit mutations and one pinned-Core mutation against the final source, each run
  with a `--tests` filter for its named test, so each log shows that one test failing and no other:
  the abort call removed, the abort outside `NonCancellable`, the abort on a reversed handle,
  `writeFile` dropping `cwd`, the uncertain begin not given up, and the abort failure not suppressed.
  `mutation-m9-no-abort-interop.log` runs `aCancelledPutAbortsItsPartAndKeepsTheConnection` with the
  abort removed: 1 test, 1 failure, `waited 10000ms until the cancelled upload removed its part`, and
  `server stop` still ends the observed PID. That run is also the interop Red, since it is the final
  test file against the TRANSFER-01 implementation. The path pass-through and "runs nothing"
  assertions have no SDK code to mutate: the SDK holds no path arithmetic and no run or exec call, so
  they are pinned by the source and by the interop cases instead.
- `full-check-02.log` - `./gradlew check` under `nix develop` with `TMPDIR=/tmp`: BUILD SUCCESSFUL. The
  log records the task list and the outcome; the counts come from the JUnit XML under
  `build/test-results/jvmTest` (268 tests, 54 skipped, 0 failures, where the skips are the pinned-Core
  classes that only run under the isolated runner). It also runs `detekt`, `ktlint`,
  `rpcCodegenTest`, and `verifyRpcContracts`.
- `ktlint-format-02.log` - the formatting pass that fixed the reported style violations; it touched only
  the four new or changed files, and every check above was rerun against the formatted source.
- `review-transfer-02.md` - the independent review (separate model) and the disposition of each finding.
- `mutate-transfer-02.py`, `run_transfer_interop.py`, `verify-transfer-02.sh` - the levers: the mutation
  harness with its snapshot, the workload that runs both classes under the isolated lifecycle and
  validates their report XML, and the one command that reruns every check against the current source.

## Official test mapping

| Pinned test | SDK verification | Class |
| --- | --- | --- |
| `tests/put.rs::a_file_lands_beside_the_terminal_keeps_its_name_and_goes_with_it` | `FileTransferCoreInteropTest.aPutNameStaysBesideItsTerminal` covers the landing folder, the kept name, the `shot-2.png` suffix when taken, the content, and the files going with the terminal. The `--on` second machine and the 8 MiB + 1 refusal are excluded: relay is out of scope, and the refusal is covered in TRANSFER-01's `fileWriteAccepts…`/`refusesAPayloadAbove…`. | A |
| `tests/put.rs::pieces_must_come_in_order_and_whole_and_go_with_their_connection` (its final part: a begun put's hidden part goes when its connection drops) | `FileTransferCoreInteropTest.aClosedConnectionRemovesItsPart`, `anAbortedPutRemovesItsPartAndFreesItsHandle` | B |
| `tests/put.rs::pieces_stop_once_their_terminal_has_finished` (`finished`, then `not_found` once dropped) | `FileTransferCoreInteropTest.aPutThatMeetsAFinishedTerminalLeavesNoPart` (the `finished` half; the `not_found` half is `anAbortedPutRemovesItsPartAndFreesItsHandle` after an abort) | B |
| `tests/put.rs::an_abort_with_a_bad_handle_is_refused` | `FileTransferCoreInteropTest.anAbortedPutRemovesItsPartAndFreesItsHandle` (`invalid_params`) | A |
| `tests/put.rs::puts_given_up_before_their_begin_ran_keep_no_slot` (20 begins on closing connections, 20 begin+abort races, 16 reusable slots then `unavailable`) | `FileTransferCoreInteropTest.anAbortedPutRemovesItsPartAndFreesItsHandle` covers only part removal and handle reuse after an abort. The begin+abort race is now sent by the SDK and held at the wire level by `FileTransferTest.abortsWhenTheCallerIsCancelledBeforeTheBeginAnswers`; its part removal is Core's `begin_read`/`puts_pending` behavior, and the 20-way race and the 16-slot accounting are Core invariants with no SDK acceptance requirement. | C, part-removal B |
| `tests/put.rs::a_late_piece_leaves_alone_a_put_that_took_its_handle_again` (abort during a waiting write, part removed later) | not reproduced: it swaps a fifo in for the part and depends on Core's own in-flight write. The SDK never writes a part, and the transfer's abort while a piece is being written is Core's `drop_transfer`/`writing` path. | C |
| `tests/put.rs::aborts_for_puts_never_begun_keep_nothing`, `malformed_begins_leave_nothing_pending` (the 64 early aborts that would end the connection) | not reproduced: the SDK sends at most one abort per begun transfer and never one per unbegun handle, so a caller cannot reach the early-abort limit through `putFile`. | C |
| `tests/put.rs::a_put_slower_than_a_deadline_lands_whole...`, `a_put_whose_caller_goes_leaves_nothing_there...`, `a_piece_past_its_deadline_keeps_the_line...`, `a_piece_never_answered_gives_the_line_up...`, `failed_puts_over_a_machine_line_never_end_it` | Core relay and machine-link internals with no SDK acceptance requirement. The SDK's own piece timeout and unknown-outcome rule is covered under [SESSION-03](../02-session.md). | C |
| `tests/put.rs::a_put_can_cross_two_machines`, `concurrent_puts_wait_when_the_recipient_is_full`, `one_handle_is_one_transfer_even_begun_twice_at_once`, `a_put_piped_into_connect_answers_after_its_caller_is_done_sending` | Core relay, slot, and CLI behavior; the SDK sends one sequential transfer per call. | C |
| `tests/files.rs::a_write_swaps_the_file_in_whole_and_keeps_what_it_was` (symlink, mode, temp cleanup, fifo, 65 MiB read, 8 MiB+1 refusal) | `FileTransferCoreInteropTest.aWriteSwapsTheFileInWholeAndKeepsWhatItWas`, `fileReadsRefuseWhatCouldBlockOrNeverEnd`, `fileWriteAcceptsTheEightMebibyteBoundaryAndCoreRefusesOneByteMore` | A/B |
| `tests/files.rs::files_are_written_read_and_edited_here_and_on_a_machine` (cwd, `--on`, edit all-or-none) | `FileTransferCoreInteropTest.filePathsFollowCwdAndAbsolutePaths`, `.fileReadGivesAWindowAndNonePastTheEnd`; the `--on` half is verified in [03-typed-rpc](../03-typed-rpc.md) | A/B |

## Scope

One SDK behavior changed: a begun upload, or a begin whose outcome is unknown, is given up on failure or
cancellation. The path and execution checks verify that the SDK neither relocates a path nor runs a
transferred byte, and that Core's landing, text, and swap rules hold. Cross-machine relay, Core's
in-flight write races, and the early-abort limit stay Core-side and are named above rather than claimed.
