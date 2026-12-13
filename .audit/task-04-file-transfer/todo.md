# TRANSFER-01 todo (poteto Feature playbook, owned diff)

Goal: verify the pinned file transfer RPCs and chunked streams for chunked transfer, completion, and size
boundaries, starting from the typed `file.read`/`file.write` bindings. Implement the missing chunk split and
client-side boundary guards. TRANSFER-02 stays untouched.

1. Trace the affected subsystem. (done: pinned schema, `schema/README.md` wire spec, pinned
   `crates/herdr-core/src/{put,files}.rs`, `src/api/put.rs`, `tests/{put,files}.rs`, typed bindings,
   `HerdrSession`, `PinnedCoreAttach`)
2. `architect` for the shape.
   - skip: the pinned contract fixes the shape (four framed RPCs, 1 MiB piece, 8 MiB total, exact cumulative
     offsets). One helper file plus two test classes is the whole surface; a separate design pass would
     restate the schema.
3. Throughput checkpoint:
   - **Blocking first steps.** Read pinned contract and harness before writing tests. Done.
   - **Independent workstreams.** n/a: one new implementation file, one unit test class, one interop test
     class; the unit and interop classes share the helper under test and cannot be parallelized without
     duplicating it.
   - **Shared mutable state.** n/a: single worktree, one writer. No other worktree or checklist touched.
   - **Smallest safe decomposition.** One owner (me): the helper and both test classes land in one
     verifiable unit.
4. TDD Red: tests for piece splitting/offsets, 8 MiB and 1 MiB boundaries, handle format, framed
   requirement, cumulative piece completion, finished size, and `file.write` base64 + 8 MiB guard. Run
   targeted test, record Red.
5. Green: implement the smallest helper that passes. Run targeted test, record Green.
6. Interop: pinned Core end-to-end chunked put (2.5 MiB binary, 8 MiB boundary) verified by `sha256sum`,
   Core-side refusals (9 MiB begin, >1 MiB piece, partial finish, plain-mode `needs_framed`), `file.read`
   window (complete/partial/empty/past-end), `file.write` 8 MiB boundary. Record.
7. Mutation: break the implementation at each guard/piece/ack and confirm the targeted tests fail.
8. Full check: `./gradlew check` under `nix develop`. Record.
9. Independent review by another model (readonly), disposition every finding, re-run affected checks.
10. Evidence README + checklist update with links; upstream test mapping with pinned paths/SHAs.
11. Commit only if every check above is green. Never commit a red or unrun check.
