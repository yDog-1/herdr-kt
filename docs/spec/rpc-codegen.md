# OpenRPC schema and code generation

## Pin and store the schema

Store the complete, committed official `schema/hc.openrpc.json` in the repository ([S03](upstream.md#source-catalog)). Record its source revision and SHA-256 in `upstream.lock` under the [upstream pinning rules](upstream.md#pin-the-upstream-version). Do not fetch a mutable `master` revision during CI or code generation.

Use the pinned `hc` binary to obtain its schema and compare it with the committed file:

```bash
hc schema > actual.openrpc.json
jq -r '.methods[].name' actual.openrpc.json | sort
```

After connecting, call `rpc.discover` if available. Compare the discovered schema with the pinned schema. Check the RPC method names against the list returned by `hello`.

Ignore differences in JSON object-key order or insignificant formatting. Do not ignore semantic differences in required properties, types, or arrays whose order has meaning. `released.openrpc.json` is an upstream compatibility baseline and does not necessarily match the schema targeted by the SDK ([S04](upstream.md#source-catalog)).

Keep the complete official schema machine-readable in the repository. Do not use a hand-written method list in this document as the authoritative API inventory.

## Generator requirements

The generator must:

- Deterministically generate the method name, argument types, result type, and Kotlin call function for every element in `methods`.
- Resolve `components` and `$ref`. Preserve the meaning of shared and recursive types, arrays, dictionaries, enums, composite types, nullability, required and optional fields, and constraints used by the pinned schema ([S03](upstream.md#source-catalog), [S14](upstream.md#source-catalog), [S15](upstream.md#source-catalog)).
- Represent omitted values, explicit `null`, and supplied values as distinct states when the contract distinguishes them. Do not assume a Kotlin default value is a server-side default.
- Define how it handles numeric precision and ranges, JSON names that differ from Kotlin names, unknown enum values, and additional fields. Do not coerce values in a way that loses information.
- Put contracts that OpenRPC cannot express in auxiliary definitions. Link each definition to its official source and tests. Fail on schema structures the generator does not recognize instead of silently ignoring them.
- Do not edit generated output by hand. Change the generator or an explicit auxiliary definition, and add tests. Record the input SHA, generator version, and generated output correspondence.
- Treat generated code as part of the public API. Check generator changes for unintended source or binary compatibility breaks.

OpenRPC defines the RPC contract, but may not define every binary state machine, event meaning, timing rule, or flow-control behavior. Track those separately against the pinned communication specification and official sources ([S05](upstream.md#source-catalog), [S08](upstream.md#source-catalog), [S11](upstream.md#source-catalog)).

The generator and its tests must meet the independent RPC inventory, contract-test, and coverage requirements in [conformance.md](conformance.md). Do not use the generated method-name list alone as proof of callable API coverage.
