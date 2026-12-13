# Phase 3. Schema and code generation

Read the [code generation requirements](../spec/rpc-codegen.md) and [RPC conformance requirements](../spec/conformance.md).

- [ ] **RPC-01** Generate the models and typed bindings for the pinned schema. Verify deterministic output, schema construct handling, and generator regressions.
  - Bounded progress: the generator now builds schema-derived descriptors (JSON name, Kotlin name, type, requiredness, nullability) for model fields and method parameters instead of per-type shape assertions. Models, decoders, method objects, and parameter encoders are rendered from those descriptors. Deterministic output and `--check` staleness are tested. Evidence: `scripts/test_rpc_codegen.py`, `.audit/task-03-typed-rpc/descriptor-unit-green.md`.
  - Open: 31 of 36 methods are unbound. Optional non-null fields, enums, dictionaries, `oneOf`, inline objects, and non-scalar parameters fail generation instead of being rendered.
- [ ] **RPC-02** Verify complete public typed RPC coverage and all parameter and result contracts. Prove the checks detect missing bindings, bad names, and bad types.
  - Bounded progress: five methods are bound (`templates.list`, `server.status`, `doc.get`, `file.read`, `file.write`). Tests cover request parameter omission/null/value, unsigned parameter encoding as JSON numbers, required-field rejection, and unknown-field retention. The generator fails on unbound names, by-position parameter structure, non-scalar parameters, and Kotlin name collisions.
  - Open: no independent check proves complete coverage, and the missing-binding check covers only the declared bound list.
- [ ] **RPC-03** Add real-server integration tests for the RPCs implemented in this phase. Defer no real-server test for an implemented RPC to phase 6.
  - Bounded progress: pinned-Core interop tests cover all five bound methods, including `file.write`/`file.read` round trip and `doc.set` then `doc.get`. Evidence: `.audit/task-03-typed-rpc/descriptor-unit-core-integration.log`.
  - Open: the remaining 31 methods have no real-server test because they have no binding.
