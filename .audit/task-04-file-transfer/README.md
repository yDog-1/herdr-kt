# TRANSFER-01 evidence

Goal: verify the pinned file transfer RPCs and the chunked upload stream for chunked transfer, completion,
and size boundaries, starting from the typed `file.read`/`file.write` bindings. TRANSFER-02 (cancellation,
mid-transfer errors, channel cleanup, file path and execution restrictions) is not touched here.

## Pinned sources

| Source | Path | SHA-256 |
| --- | --- | --- |
| OpenRPC schema (36 methods, version 1.3.2, Core 0.1.23) | `schema/hc.openrpc.json` | `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8` |
| Wire specification | `schema/README.md` at `d2148434`, lines 42-45: `terminal.attach` and the four upload methods require framed mode | `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b` |
| `put` limits and handle format | `crates/herdr-core/src/put.rs` at `d2148434` | `4bac1f7f14a0ca6c078d0c39b040177f458f5cad00afd3a52843d6d491afabbb` |
| `terminal.put_*` handlers | `crates/herdr-core/src/api/put.rs` at `d2148434` | `186ec3eb76b07a30e282269cbe3759801d3a2247b2852f2bbffd9d25d1d960b0` |
| `file.read`/`file.write`/`file.edit` behavior | `crates/herdr-core/src/files.rs` at `d2148434` | `7039f759a5a27e7560c4ebea2a0c97e8b1808457603773e4e88852af80d7d638` |
| Official put tests | `crates/herdr-core/tests/put.rs` at `d2148434` | `e14104f97d35ee0b53963e21e1c3aee28ebf0de8df7f80c793a581facd469b18` |
| Official file tests | `crates/herdr-core/tests/files.rs` at `d2148434` | `ec52c9da60cc8d2b920a79573b611aafd2cbd271f6f6884489c9ab279937e222` |

Retrieved from `https://raw.githubusercontent.com/herdrdev/herdr-core/d21484342a1431b018f41e753b328ad049983649/...`
on 2026-12-13 UTC. The source checkout used while reading is `/tmp/herdr-core-0123.lBR8Ku`, whose
`crates/herdr-core/{src/put.rs,src/api/put.rs,src/files.rs,tests/put.rs,tests/files.rs}` are byte-identical
to those pinned files (`cmp` clean).

Runtime: official Linux x86_64 asset `/tmp/herdr-core-official-0123.V2SilE/herdr-core`, SHA-256
`10efdba04b80f46be9c13a68fc28f9293084456f778f60c49f1ed0e4e6eedbee`, reports `hc 0.1.23`. The local
archive `/tmp/herdr-core-0.1.23-official.tar.gz` has SHA-256
`c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`, matching `upstream.lock`; extracting
`herdr-core` from it gives the binary SHA above.

## The change

`src/commonMain/kotlin/dev/herdr/sdk/session/FileTransfer.kt` (new, convenience API in the session
namespace, not a generated RPC binding):

- `MAX_TRANSFER_BYTES = 8 MiB`, `MAX_TRANSFER_PIECE_BYTES = 1 MiB` from the pinned parameters.
- `FileTransferException : SessionException` for a transfer that breaks the pinned contract either
  before any request (refused, nothing sent) or after sending (a Core reply that contradicts the bytes
  sent or the size begun). A post-send failure can leave an open part that Core drops with its
  connection or terminal; `terminal.put_abort` is the explicit path, and cancellation/cleanup is
  TRANSFER-02.


- `HerdrSession.putFile(terminal, name, bytes, transfer)` refuses a plain-mode session (the wire spec puts
  the four upload methods in framed mode), a handle outside 16-64 hex digits, and a payload above 8 MiB,
  then runs `terminal.put_begin` -> 1 MiB `terminal.put_chunk` pieces at the exact cumulative offset ->
  `terminal.put_finish`. Each `PutPieceResult.bytes` must equal the bytes sent so far, the began handle
  must be echoed, and `PutResult.bytes` must equal the begun size. Nothing is retried.
- `HerdrSession.writeFile(path, bytes, cwd, on)` base64-encodes bytes for `file.write` and refuses more
  than 8 MiB raw before sending.

## Evidence

- `unit-red.log` - the behavioral Red before the helper existed as a chunked pipeline: 8 of 10
  `FileTransferTest` cases fail (no split, no client guards, no framed check, no acknowledgement or
  completion checks); the two cases the naive single-request body satisfies pass.
- `unit-green.log`, `unit-green.xml` - `FileTransferTest`, 11 tests, 0 skipped, 0 failures after the
  implementation and the review fixes. Cases: 2.5 MiB split into 1 MiB/1 MiB/0.5 MiB at offsets
  0/1048576/2097152 with exact reassembly; the 8 MiB boundary in eight pieces; an empty file with no
  piece; the 8 MiB+1 client refusal with no request sent; five malformed handles refused with no request
  sent; an uppercase hex handle accepted; a wrong echoed handle failing before any piece; the framed-mode
  refusal on a plain session with only `hello` sent; a short cumulative acknowledgement failing before
  `finish` with its count and offset in the message; a wrong finished size failing; `writeFile` sending
  exact base64 plus cwd and refusing 8 MiB+1 with no request.
- `interop-green.log`, `interop-green.xml` - `FileTransferCoreInteropTest` against the pinned official
  Core through `.audit/task-04-file-transfer/run_isolated.py`: 6 tests, 0 skipped, 0 failures, and the
  runner printed the observed `server.status` PID and confirmed it exited after `server stop`. The same
  run re-ran the 10 unit tests. Isolated identity: fresh `HC_SESSION=build03-<32 hex>`, HOME and
  XDG_RUNTIME/STATE/CONFIG/CACHE/DATA directories under a new `herdr-build-03-*` root,
  `GRADLE_USER_HOME` inside that root, deadline-bounded workload in its own PID namespace, `TMPDIR=/tmp`.
  Cases: a 2.5 MiB binary chunked put lands whole plus a zero-byte put, both verified by `sha256sum`
  through `machine.exec`; the exact 8 MiB put lands whole, same verification; Core refuses a 8388609-byte `put_begin`, a 1048577-byte
  `put_chunk`, and a partial `put_finish` with `invalid_params`; a plain-mode `put_begin` returns
  `needs_framed`; `file.read` returns the whole window, a two-line window with `first`/`last`/`lines`, an
  empty window with `last < first`, `invalid_params` past the end, and an empty file with `last < first`;
  `file.write` accepts exactly 8388608 bytes (content verified by `sha256sum`), the client refuses
  8388609 with no file left, and Core refuses the same size directly with `invalid_params`.
- `mutation-*.log` and `mutation-m2-single-piece-interop.log/.xml` - eight unit mutations and one
  pinned-Core mutation against the final file, each failing its intended test and nothing else: upload
  size guard removed, single-piece send, cumulative acknowledgement not checked, framed check removed,
  wrong chunk offset, finished-size check removed, write size guard removed, echoed-handle check removed.
  Each unit log names the one failing test and the build failure; the pinned-Core mutation fails
  `chunkedPutLandsBinaryBytesWholeAndCompletes` (1 test, 1 failure) while `server stop` still ends the observed
  PID. The implementation was restored to `FileTransfer.kt.green` after each run, and its SHA-256
  `a58388d1fa164629d3099856077dd1861d7911b12a7ced5cfa8d20d3c1705325` matches the final source file.
  `mutate.py` is the harness and re-snapshots the green file on every run.
- `full-check.log` - `./gradlew check` under `nix develop` with `TMPDIR=/tmp`: BUILD SUCCESSFUL, 254
  tests, 45 skipped (the pinned-Core classes, which only run under the isolated runner), 0 failures. It
  also runs `detekt`, `ktlint`, `rpcCodegenTest`, and `verifyRpcContracts`.
- `ktlint-format.log` - the formatting pass that fixed the reported style violations before the final
  check; it touched only the three new files.
- `review.md` - the independent review (separate model) and the disposition of each finding.

## Official test mapping

| Pinned test | SDK verification | Class |
| --- | --- | --- |
| `tests/put.rs::pieces_must_come_in_order_and_whole_and_go_with_their_connection` (9 MiB begin, bad handle, taken handle, wrong offset, past size, partial finish) | `FileTransferTest.splitsAFileAtTheOneMebibytePieceBoundary`, `.refusesATransferHandleOutsideSixteenToSixtyFourHexDigits`, `.failsWhenCoreEchoesAnotherHandle`; `FileTransferCoreInteropTest.coreRefusesAnOverSizeBeginAnOverSizePieceAndAPartialFinish` | A/B |
| `tests/put.rs::a_file_lands_beside_the_terminal_keeps_its_name_and_goes_with_it` (8 MiB bound, too big refused) | `FileTransferCoreInteropTest.putAtTheEightMebibyteBoundaryLandsWhole`, `.coreRefusesAnOverSizeBeginAnOverSizePieceAndAPartialFinish`, `FileTransferTest.refusesAPayloadAboveEightMebibytesBeforeAnyRequest` | A/B |
| `tests/files.rs::files_are_written_read_and_edited_here_and_on_a_machine` (write/read here and on a machine, offset/limit window, 8 MiB write bound) | `FileTransferCoreInteropTest.fileReadGivesAWindowAndNonePastTheEnd`, `.fileWriteAcceptsTheEightMebibyteBoundaryAndCoreRefusesOneByteMore`; the `edit` and `--on` assertions are bound and real-server verified under `docs/progress/03-typed-rpc.md` | A |
| `tests/files.rs::a_write_swaps_the_file_in_whole_and_keeps_what_it_was` (symlink, mode, temp cleanup, fifo, 65 MiB read, 8 MiB+1 refusal) | the 8 MiB+1 refusal and no-file-left assert in `.fileWriteAcceptsTheEightMebibyteBoundaryAndCoreRefusesOneByteMore`; symlink, mode, fifo, and 65 MiB path checks belong to TRANSFER-02's path restrictions | B/C |
| `tests/put.rs` slow-uplink, deadline, abort-race, terminal-finished, and connection-drop cases | TRANSFER-02 (cancellation, mid-transfer errors, channel cleanup), or Core relay internals with no SDK acceptance requirement | C |

## Scope

Transfers here are the SDK's client path: one framed session, direct connection, the pinned four upload
methods, and the `file.read`/`file.write` inline path. Cross-machine relay, abort/cancel races, part-file
cleanup, and path/exec restrictions are TRANSFER-02. No request is retried, and a refused call sends
nothing, so an unknown outcome is never manufactured by a guard.
