# Phase 3. Schema and code generation

Read the [code generation requirements](../spec/rpc-codegen.md) and [RPC conformance requirements](../spec/conformance.md).

- [ ] **RPC-01** Generate the models and typed bindings for the pinned schema. Verify deterministic output, schema construct handling, and generator regressions.
- [ ] **RPC-02** Verify complete public typed RPC coverage and all parameter and result contracts. Prove the checks detect missing bindings, bad names, and bad types.
- [ ] **RPC-03** Add real-server integration tests for the RPCs implemented in this phase. Defer no real-server test for an implemented RPC to phase 6.
