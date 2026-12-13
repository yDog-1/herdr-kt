# Schema-derived typed RPC descriptors — evidence

## Goal and scope

Advance the pinned schema toward a general typed RPC generator by replacing the
per-type shape assertions and single handwritten Kotlin template in
`scripts/rpc_codegen.py` with schema-derived descriptors. The unit binds five
methods (`templates.list`, `server.status`, `doc.get`, `file.read`,
`file.write`). It does not claim complete coverage.

Source: Core v0.1.23, commit `d21484342a1431b018f41e753b328ad049983649`;
`schema/hc.openrpc.json` SHA-256
`bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`.

## Shape

`parse_type`, `parse_model`, and `parse_method` build descriptors:
`Member { json_name, kotlin_name, type, required, nullable }`,
`ModelDescriptor { kotlin_name, fields }`,
`MethodDescriptor { json_name, object_name, function_name, params, result }`.
Renderers turn descriptors into data classes, decoders, method objects, and
parameter encoders. The type vocabulary is `String`, `Boolean`, `UInt` (`uint32`),
`ULong` (`uint`/`uint64`), `List<T>`, `JsonElement` (schema `true`), and `$ref`.

Nullable is read from `type: [X, "null"]` or `anyOf: [X, {type: null}]`. Required
members render `T` or `T?`; optional nullable members render
`OptionalNullable<T>` with `= OptionalNullable.Omitted`. Models are collected
transitively from the bound methods' params and results only.

## Compatibility

- Published declarations are unchanged: `OptionalNullable`,
  `OptionalNullableString` (kept for `TemplateInfo.error` by one schema-checked
  legacy override), `TemplateInfo`, `TemplatesResult`, `CoreInfo`, `HolderInfo`,
  `StatusResult`, `TemplatesRpc.list`, `ServerStatusRpc.status`. The two method
  decoders now state their return type explicitly.
- `TemplatesRpc` keeps its published object name through one schema-checked
  legacy method-name entry; new methods use the derivation rule
  (`doc.get` → `DocGetRpc.get`).
- Required-field decoding now reports `IllegalArgumentException` with the field
  name everywhere. The template decoder used to leak `NoSuchElementException`
  from `Map.getValue`; `TemplatesRpcTest` records the new expectation.

## TDD evidence

- `descriptor-unit-red.log`: the new generator tests fail at base `7f4c46f`
  (descriptor API absent; pinned output has no `DocGetRpc`).
- `descriptor-unit-kotlin-red.log`: `DocGetRpcTest`, `FileRpcTest`, and the
  interop additions fail to compile at base because the bindings do not exist.
- `descriptor-unit-kotlin-green.log`: the targeted RPC tests pass after
  regeneration: `DocGetRpcTest` 3, `FileRpcTest` 3, plus `TemplatesRpcTest` and
  `ServerStatusRpcTest`.
- `descriptor-unit-check.log`: `nix develop --command ./gradlew check --no-daemon
  -PrpcPython=python3` passed at the final state. It ran 26 generator tests,
  `jvmTest`, Detekt, ktlint, `verifyRpcContracts`, and `check`.
- `descriptor-unit-core-integration.log`: `TMPDIR=/tmp python3
  scripts/build-03/lifecycle.py ...` ran the four pinned-Core interop tests with
  `tests="4" skipped="0" failures="0"`. Lifecycle confirmed the observed Core PID
  exited after shutdown. Covered: `templates.list`, `server.status`,
  `file.write` + `file.read` round trip, and `doc.set` then `doc.get`.

## Behavior tests added

- `DocGetRpcTest`: only supplied parameters are sent; `OptionalNullable` maps the
  omitted, explicit null, and supplied remote states to absent key, `null`, and a
  string; `value` decodes as arbitrary JSON; unknown fields are kept; a missing
  required result field throws `IllegalArgumentException` naming it.
- `FileRpcTest`: `limit` is encoded as a JSON number (not a string), `cwd` as
  explicit null, omitted parameters stay absent; required strings are sent as
  exact params; `first`/`last`/`lines`/`bytes` decode as `ULong`; a missing
  required result field throws.
- Generator tests: descriptor rendering of required, nullable-required, optional
  nullable, arrays of refs, nested refs, `JsonElement`, and unsigned types;
  deterministic output; located failures for enum, `oneOf`, dictionary, inline
  object, optional non-null, `uint16`, non-zero minimum, missing required
  property, Kotlin name collisions, array parameters, by-position structure, and
  unbound method names.

## Remaining work

Optional non-null members (schema defaults), enums, dictionaries, `oneOf`, inline
objects, signed integer and `number` formats, non-scalar parameters, and the
remaining 31 methods are unbound and fail generation with a located error.
Schema `description` text is not rendered as KDoc yet; only the two interface
types keep their doc comments. RPC-01, RPC-02, and RPC-03 stay open. No commit was
created; the worktree holds uncommitted changes at base `7f4c46f`.
