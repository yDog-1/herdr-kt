# TRANSFER-01 independent review

Reviewer: `pstack:poteto-agent`, model `openai/gpt-6.2-sol` (different family from the author's
`deepseek/deepseek-v4.1-flash-1017`), read-only. Basis: the pinned sources under `/tmp/pinned-src`, the
worktree specs, the three new files, and the audit logs. The reviewer did not run Gradle because other
worktrees had daemons running; every check below was run by the author after the fixes, and the logs in
this folder are the record.

## Findings and disposition

| # | Severity | Finding | Disposition |
| --- | --- | --- | --- |
| 1 | should-fix | `FileTransferException` KDoc said "Nothing was sent", but `putFile` also throws it after requests for a wrong echoed handle, a short piece acknowledgement, or a wrong finished size, where Core may still hold an open part. | Fixed. The class KDoc now names both cases and says a post-send failure can leave an open part that Core drops with the connection or terminal, with `terminal.put_abort` as the explicit path (TRANSFER-02). The `@throws` paragraph lists the post-send cases too. |
| 2 | should-fix | The evidence README claimed the restored snapshot matched the reviewed file, but the file had changed (SHA `33c1460b…` vs snapshot `621bdec4…`), so the mutation logs certified different source text. | Fixed. `FileTransfer.kt.green` is now a snapshot of the final file (SHA-256 `a58388d1fa164629d3099856077dd1861d7911b12a7ced5cfa8d20d3c1705325`), and all eight unit mutations, the real-Core mutation, the unit run, the interop run, and `./gradlew check` were rerun against it. |
| 3 | note | The plain-mode test named "four upload methods" but only exercises the guard before `put_begin`; `terminal.put_abort` is never guarded. | Test renamed to `refusesTheChunkedUploadOnAPlainConnection`. `put_abort` belongs to TRANSFER-02 (cancellation and cleanup), so no guard was added here. |
| 4 | note | The echoed-handle check had no failing test when removed. | Added `failsWhenCoreEchoesAnotherHandle` (script replies another handle; no piece sent) and mutation `m8-handle-echo-not-checked`. |
| 5 | note | `"$piece.bytes"` is a simple template, so the message printed `PutPieceResult(bytes=…).bytes` and the assertion matched only the offset. | Fixed with concatenation. The assertion now checks `acknowledged 0 bytes` and `ending at 1048576`, which the broken rendering cannot satisfy. |
| 6 | note | Unused `MEBIBYTE` constants; the interop suite had no zero-byte put. | Constants removed. The 2.5 MiB interop case now also puts an empty file and verifies its zero-byte content with `sha256sum`, so the zero-size boundary is real-Core verified. |
| 7 | - | TRANSFER-02 scope: no cancellation, abort, cleanup, or path/exec restriction landed. | Confirmed; only the TRANSFER-01 checklist line changed. |

No blocker was reported, and the reviewer found no wrong or missing guard against the pinned contract:
handle length/charset matches `put::valid_handle` (uppercase included), the framed check matches the wire
specification and `needs_framed`, the 8 MiB and 1 MiB bounds match `MAX_BYTES`/`MAX_PIECE`, and the
cumulative offset and acknowledgement rules match `terminal_put_chunk`.
