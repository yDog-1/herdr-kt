# `server.status` typed RPC evidence

## Source and scope

The accepted API source is Core v0.1.23, commit `d21484342a1431b018f41e753b328ad049983649`, with `schema/hc.openrpc.json` SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`.

This unit adds a public `ServerStatusRpc.status(session)` caller and typed `StatusResult`, `CoreInfo`, and `HolderInfo` results. It uses the existing `HerdrSession.call` boundary. It also replaces the template-only `OptionalNullableString` with a generic `OptionalNullable<T>` and migrates its caller test.

The generated result retains unknown fields at each decoded object level, requires schema-required fields, and rejects null for non-nullable required values. It parses `uint32` as `UInt` and the pinned Core's 64-bit `usize` counters as `ULong`. The integer parser accepts exact integral JSON forms such as `1.0` and `1e0`, rejects out-of-range values and invalid numeric forms, and does not convert through `Double`. Boolean decoding rejects quoted JSON strings. Optional nullable properties distinguish omission, explicit null, and a value.

## TDD

`server-status-red.log` records the pre-implementation run of `ServerStatusRpcTest`, which failed compilation because `ServerStatusRpc` and `OptionalNullable` did not exist at base `86702f9`.

After implementation, `ServerStatusRpcTest` passes against `HerdrSession` and a recording transport. It checks the exact method and empty params, nested typed results, unknown fields at root and nested levels, missing and null required fields, 64-bit counter boundaries, integral decimal/exponent number forms, malformed numeric forms, quoted booleans, and omitted/null/value states. `TemplatesRpcTest` still passes after migration to the generic optional type.

The independent reviews found eight issues across three rounds. The implementation corrected the counter width, quoted and noncanonical boolean handling, integral JSON number parsing, parameter-structure validation, and a Python boolean-versus-number comparison in schema shape checks. It also restores the existing public `OptionalNullableString` type and `TemplateInfo.error` signature while keeping generic `OptionalNullable<T>` for new status fields. The new status decoder keeps precise required-field errors; the existing template decoder retains its original missing-field exception behavior. `review-fixes-red.md` and `followup-review-red.md` record the reproduced failures. The final independent reviewer confirmed all issues fixed with no remaining findings.

## Verification

- `nix develop --command ./gradlew check --no-daemon -PrpcPython=python3 --rerun-tasks` passed. The run executed all 23 generator tests, `jvmTest`, Detekt, ktlint, codegen verification, and `check`. See `server-status-full-check.log`.
- `TMPDIR=/tmp python3 scripts/build-03/lifecycle.py --ready-timeout 15 --command-timeout 180 --workload-command nix develop --command ./gradlew jvmTest --tests dev.herdr.sdk.session.HerdrSessionCoreInteropTest.templatesListDecodesAgainstThePinnedCore --tests dev.herdr.sdk.session.HerdrSessionCoreInteropTest.serverStatusDecodesAgainstThePinnedCore --no-daemon -PrpcPython=python3` passed both real-Core tests. Lifecycle confirmed the observed Core PID exited after shutdown. See `server-status-core-integration.log`.
- `nix flake check --no-build` passed for `x86_64-linux`; Nix omitted incompatible `aarch64-linux` and `aarch64-darwin`. See `server-status-flake-check.log`.
- `git diff --check` passed at evidence capture.

## Remaining work

The generator still uses an explicit, strict set of schema shapes and a Kotlin template. `OptionalNullable<T>`, shared decoding, nested refs, and arrays are reusable, but arbitrary schema-property-to-Kotlin generation is not implemented. Only `templates.list` and `server.status` are callable typed bindings. RPC-01, RPC-02, and RPC-03 remain open; this unit does not close the 36-method API, the independent complete coverage check, or real-Core coverage for every method. The phase 3 checklist stays unchecked.

No commit was created. The assigned worktree remains at base `86702f9` plus uncommitted changes.
