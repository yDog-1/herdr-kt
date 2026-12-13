# Independent review of the construct-coverage unit

One read-only reviewer, on a different model from the implementer, audited the uncommitted diff against HEAD `709ff7f`. It reported six findings. All six are fixed in the worktree.

## Findings and dispositions

1. **No Red evidence for the new Kotlin behaviour tests.** Accepted. Recorded real Red: two targeted breakages in the generator's Kotlin helpers (optional omission written as null, unsigned range checks removed) made `OptionalMemberRpcTest` and `NumericDecodeRpcTest` fail, then the restored generator made them pass. Evidence: `schema-construct-kotlin-red.log`, `schema-construct-kotlin-green.log`.
2. **README claimed the 13 unbound methods fail generation.** Accepted. The README now states they stay out of `BOUND_METHODS` and gives the reason for each group, including that `machine.add` also hits the reserved `session` parameter name.
3. **README gave the wrong argument order for `FileEditRpc.edit`.** Accepted. The example now reads `edit(session, edits, path)`.
4. **Type-less schemas silently dropped recognized keywords.** Accepted. The type-less branch now rejects every keyword except `description` and `default`. Three generator cases cover `format`, `items`, and `minimum`.
5. **Non-finite `Double` values could reach the wire.** Accepted. Scalar `Double` parameters now encode through `encodedDouble`, which throws unless the value is finite, matching the decode guard. A Kotlin test proves the request is never sent for `Double.NaN`.
6. **Three assertions could not fail.** Accepted. The `additionalProperties`, `buildJsonObject {`, and `requiredMap(` boilerplate assertions are removed; the exact-call assertions in the same tests remain.

## Re-verification after the fixes

- `scripts/test_rpc_codegen.py`: 36 tests, OK.
- `./gradlew check`: green (`constructs-check.log`).
- Pinned-Core interop through `scripts/build-03/lifecycle.py` with `TMPDIR=/tmp` inside `nix develop`: 11 tests, 0 skipped, 0 failed, and the observed Core PID exited after `server stop` (`constructs-core-final.log`).
- Public API check re-run: no public declaration removed and no existing model shape changed.

## Reviewer checks that found nothing

Public declaration diff against HEAD, encode/decode symmetry for every new construct, integer token and range parsing, recursive `WaitResult` rendering, generated line width, generated-file freshness, schema pin, and the interop report counts.
