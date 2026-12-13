# TRANSFER-02 todo (poteto Feature playbook, owned diff, no commit)

Goal: verify cancellation, mid-transfer errors, channel cleanup, and the file path and execution
restrictions for the pinned file transfer contract, adding `terminal.put_abort` and part cleanup to the
TRANSFER-01 upload path. Base: `a759a31`. Worktree: `herdr-kt.task-04-file-transfer`.

1. Trace the affected subsystem.
   (done: pinned `crates/herdr-core/src/{put.rs,api/put.rs,files.rs}` and `tests/{put.rs,files.rs}` at
   `d2148434`, `schema/hc.openrpc.json`, `docs/spec/{protocol,conformance,security,testing}.md`,
   `FileTransfer.kt`, `FileTransferTest`, `FileTransferCoreInteropTest`, `PinnedCoreAttach`,
   `scripts/build-03/lifecycle.py`)
2. `architect` for the shape.
   - skip: the abort is one wrapped call in the existing `putFile` pipeline plus tests. The pinned
     `terminal.put_abort` handler and `drop_transfer` fix the shape; a design pass would restate them.
3. Throughput checkpoint.
   - **Blocking first steps.** Read the pinned abort, cleanup, and path code and the harness first. Done.
   - **Independent workstreams.** n/a: one implementation file and the two transfer test classes share
     it; splitting them would duplicate the helper under test and the isolated-Core harness.
   - **Shared mutable state.** n/a: single worktree, one writer, no other worktree or checklist touched.
   - **Smallest safe decomposition.** One owner (me): abort in `FileTransfer.kt`, unit cases, interop
     cases, one verifiable unit each, checked before the next.
4. TDD Red: unit cases for abort on a failed piece, abort when the caller is cancelled, the path the
   helper writes and never executes, and the new abort in the existing failure assertions. Run
   `FileTransferTest`, record Red (2 new behaviors fail; path case is unchanged behavior and passes).
5. Green: the smallest change that aborts its begun transfer on any post-begin failure under
   `NonCancellable`. Run `FileTransferTest`, record Green. (done: `unit-green-02.log`, 14 tests, 0
   failures; the cancelled-wait case needed the reply withheld rather than a cancelled write, because a
   cancelled write closes the session by design and Core then drops the part with the connection.)
6. Interop: cancellation through a delaying transport, a Core mid-transfer `finished` refusal, explicit
   abort (part removed, handle refused after, not_found after abort), a closed connection, put names
   staying beside their terminal, `file.*` cwd and absolute paths plus fifo/64 MiB/text refusals,
   symlink/mode/no temp left, and no automatic execution of transferred bytes. Run through
   `.audit/task-04-file-transfer/run_isolated.py`; record. (done: `interop-green-02.log`, 29 tests, 0
   skipped, 0 failures, Core PID exited.)
7. Mutation: break the abort (removed, no `NonCancellable`, wrong handle), the path pass-through, and
   confirm the targeted tests fail. (done: `mutation-m9..m12` unit logs and
   `mutation-m9-no-abort-interop.log`, each failing only its named test; rerun after the freeze.)
8. Full check: `./gradlew check` under `nix develop` with `TMPDIR=/tmp`. Record. (done once:
   266 tests, 54 skipped, 0 failures; rerun after the review fixes and the freeze.)
9. Independent review by another model (readonly), disposition every finding, re-run affected checks.
   (done: `review-transfer-02.md`. One unresolved leak path was found — a begin whose answer never came
   left a part — and fixed with unit case `abortsWhenTheCallerIsCancelledBeforeTheBeginAnswers` and
   mutation m13; the suppressed-abort claim gained `suppressesAFailedAbortOnTheOriginalFailure` and
   mutation m14; two mapping rows and four wording defects were fixed. `verify-transfer-02.sh` reran
   every check after the fixes.)
10. Evidence README + checklist update with links; upstream `tests/put.rs` and `tests/files.rs` assertion
    mapping by class. (done: `README-transfer-02.md`, `docs/progress/04-file-transfer.md`.)
11. Commit
    - skip: the operator's kickoff says not to commit; unmerged evidence stays in the worktree.
