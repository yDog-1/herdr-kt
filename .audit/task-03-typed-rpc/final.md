# Typed RPC continuation evidence

## Scope delivered

From base `4cf6cfd3bf55868b436b4fd75cbbeb50a6f7b03d`, this slice adds a schema-derived public `TemplatesRpc.list(session)` binding and typed `TemplatesResult` / `TemplateInfo` models for Core `templates.list`. The binding calls through `HerdrSession.call`. The model preserves unknown JSON fields and distinguishes an omitted optional nullable `error`, explicit null, and a string value.

The source contract is pinned Core v0.1.23, commit `d21484342a1431b018f41e753b328ad049983649`, `schema/hc.openrpc.json` SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`.

The generator intentionally supports only this one method/model shape in Kotlin output. It rejects changes to any part of the supported schema definitions rather than generating incomplete bindings. The full manifest remains generated for the entire schema, but it is not evidence of complete public typed RPC coverage.

## TDD and review evidence

- `TemplatesRpcTest.templatesListSendsOfficialMethodAndDecodesTypedResult` exercises the public binding through `HerdrSession`, checking the wire method, empty named parameters, typed required fields, omitted/null handling, and unknown fields.
- Its first execution exposed a decoder defect: the generated decoder tried to read the `JsonObject` itself as a primitive. After fixing property lookup, the focused test passed.
- A second schema regression case was added for root-level `additionalProperties: false`. Before the fix, the generator returned success for that unsupported schema change. The generator now compares each complete supported schema object with its expected shape, and the test passes.
- `scripts/test_rpc_codegen.py` tests deterministic Kotlin artifact generation and stale-output rejection. `verifyRpcContracts` checks the pinned manifest and generated Kotlin output.
- The initial read-only independent review found two actionable issues: unsupported root-level schema keywords were ignored, and this audit summary described the earlier manifest-only work. Both were corrected. A fresh independent follow-up review found no actionable findings. The follow-up reviewer could not run Python checks because its system Python lacked PyYAML; the parent reran the full check in `nix develop` and all 23 generator tests passed. See `review.md`.
- The no-comments review reported no edits. Public KDoc stays because it describes API-visible null/omission and unknown-field behavior. Generated schema/version banners stay as provenance in generated source.

## Verification

- `nix develop --command ./gradlew check --no-daemon -PrpcPython=python3 --rerun-tasks` — passed. The recorded run executed 23 Python generator tests, Kotlin/JVM tests, detekt, ktlint, generated-output verification, and `check`; see `continuation-check.log`.
- `nix flake check --no-build` — passed on `x86_64-linux`. `aarch64-linux` and `aarch64-darwin` are incompatible with this host; see `continuation-flake-check.log`.
- `nix develop --command python3 scripts/rpc_codegen.py --check --kotlin-output src/commonMain/kotlin/dev/herdr/sdk/rpc/generated/TemplatesRpc.kt` — passed; see `continuation-generator-check.log`.
- `git diff --check` — passed at evidence capture.
- The first pinned-Core integration attempt failed before testing because the worktree-local socket path exceeded the platform limit. A subsequent isolated lifecycle run with `TMPDIR=/tmp` passed all four `HerdrSessionCoreInteropTest` tests, including `templatesListDecodesAgainstThePinnedCore`, with zero skips or failures; the lifecycle runner confirmed that its observed Core PID exited after server stop. RPC-03 remains open for the full set of bindings.

## Remaining requirements

`docs/progress/03-typed-rpc.md` stays unchecked. RPC-01 still requires bindings/models for every schema method and broader generator construct coverage. RPC-02 still requires independent complete public API coverage and parameter/result contract checks. RPC-03 still requires real-Core coverage as the remaining bindings are implemented.

No commit or PR was created. Changes and evidence are confined to the assigned worktree.
