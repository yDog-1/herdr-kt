# TERMINAL-02 task checklist

Goal: verify terminal-generated responses and size control against the pinned Core, including
capability negotiation, the non-negotiated fallback, and the applicable official multi-viewer tests
(Core v0.1.23 at `d2148434`, runtime binary `10efdba0…`). No commit.

- [x] Trace the affected subsystem: `schema/README.md` attach/capability clauses, Core
      `viewers.rs::viewer_input/apply_size/touch`, `input.rs::Gate::viewer_from`, `api.rs::terminal_attach`,
      App v0.1.21 `src/hc.rs::attach/automatic_input/resize` and its two S11 tests.
- [x] Record the design: capability tuple (hello feature AND attach confirmation) held per attach
      stream; `writeAutomaticInput` picks kind 6 or falls back to DATA; no dedup, no byte inspection.
- [x] Red: `TerminalAutomaticInputTest` (compile red: `writeAutomaticInput` does not exist).
- [x] Red log recorded in `.audit/task-04-terminals/terminal-02-red.log`.
- [x] Green: `FrameKind.AUTOMATIC_INPUT`, `ChannelStream.writeAutomaticInput`, attach negotiation in
      `HerdrSession.openChannel`.
- [x] Green log recorded in `.audit/task-04-terminals/terminal-02-green.log`.
- [x] Real-Core interop tests for automatic input, size ownership, in-band resize, stalled viewer,
      program end, two-viewer reply forwarding (`TerminalViewerControlInteropTest`), then extended
      after review with split-at-every-byte replies, zero-cell activity, image-answer ordering, and
      the no-answer bound.
- [x] Mutation runs: always-tag, never-tag, skip-hello-check, ignore-attach-confirmation, and
      dedupe mutants, plus the always-DATA mutant against the pinned Core with its JUnit failure kept.
- [x] Real-Core stability: three consecutive isolated runs green (`terminal-02-interop-r1/r2/r3.log`).
- [x] Independent review by a subagent that did not write the change, on another model
      (`terminal-02-review.md`): verdict defensible, 10 findings, all fixed in this unit of work.
- [x] Review fixes: quiet-gate classification and exclusion list, `docs/decisions/` file, distinct
      in-band payload, zero-cell activity control, KDoc truthfulness, JUnit artifacts for the mutation
      and the overflow race, `bufferedByteCount` assertion, unknown-kind routing test, comment and
      warning cleanup.
- [x] Full `./gradlew check` under `nix develop` (JDK 17 toolchain): 237 tests, 39 skipped, 0 failed.
- [x] Evidence `.audit/task-04-terminals/terminal-02.md`, the review file, the decisions file, and the
      `docs/progress/04-terminals.md` update.
- [ ] skip: commit (the kickoff forbids committing).
- [ ] skip: no-comments review round (not part of the kickoff bar; the new comments carry the pinned
      contract facts the review round would ask for).
