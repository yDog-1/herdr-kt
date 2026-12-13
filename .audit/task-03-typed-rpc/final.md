# Task 03: Verified unit and remaining work

## Verified unit

This work adds a deterministic schema-to-contract-manifest stage. It reads the pinned OpenRPC schema, verifies its SHA-256 against `core.schema.sha256` in `upstream.lock`, and emits `codegen/rpc-contracts.json`. The manifest preserves the OpenRPC version, info, components, methods, and their parameter/result schemas. It is an intermediate generator artifact, not a public typed RPC API.

The pin reader uses PyYAML's base loader, checks mapping keys for duplicates and string types, rejects mismatched or unsupported YAML tags, and validates that the selected digest is exactly 64 lowercase hexadecimal characters. Tests cover non-core digest decoys, nested flow-mapping decoys, comments, duplicate keys, invalid tags, parser-depth errors, and schema/manifest comparison. JSON parsing tests also cover non-standard constants, duplicate keys, decimal fidelity, recursive type-aware contract equality, and deterministic output.

The generated manifest matches the pinned schema structurally: **36 RPC methods** and **39 component schemas**. These counts describe the manifest inventory only; they do not mean that callable typed RPC bindings or conformance are complete. The pinned schema SHA-256 is `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`.

Gradle's `check` runs both the Python generator tests and manifest freshness verification. The Nix development shell supplies Python 3 with PyYAML; README setup instructions include the dependency for non-Nix use.

## Verification evidence

- `nix develop --command ./gradlew check --no-daemon -PrpcPython=python3` — passed; all 21 generator tests passed and `verifyRpcContracts` succeeded. See `final-check.log`.
- `nix flake check` — passed on `x86_64-linux`; Nix omitted `aarch64-linux` and `aarch64-darwin` as incompatible on this host. See `final-flake-check.log`.
- `nix develop --command python3 scripts/rpc_codegen.py --check` — passed.
- Structural comparison of the pinned schema and generated manifest — passed for methods and component schemas.
- `git diff --check` — passed.
- Independent follow-up review — no actionable findings after fixes.

## Remaining work

- Implement and verify the complete typed models and RPC bindings (RPC-01).
- Prove complete public typed RPC coverage and all parameter/result contracts (RPC-02).
- Add real-Core integration tests for implemented RPCs (RPC-03).

RPC-01, RPC-02, and RPC-03 remain unchecked in `docs/progress/03-typed-rpc.md`. No commit was created; work remained in the assigned task worktree.
