# Phase 6. Full verification

Read the [conformance gates](../spec/conformance.md#coverage-and-reporting) and [CI requirements](../spec/ci.md).

- [ ] **VERIFY-01** Reconcile the expected and passing real-server RPC sets. Verify all typed bindings and parameter and result contracts.
  - The [RPC evidence ledger](../conformance/report-blocker.md) maps all 36 schema methods to mandatory pinned-Core tests. It records full real-server evidence for `rpc.discover`. The other methods retain partial evidence. The release build runs the independent payload fixture validator, which does not establish full payload or real-server coverage. Complete the remaining contract audit before closing this item.
- [ ] **VERIFY-02** Verify every applicable frame, event, capability, and stream transition. Check that all class A and B official tests pass and that class C exclusions leave no SDK coverage gap.
- [ ] **VERIFY-03** Run the compatibility matrix, security checks, and regressions. Publish coverage and test reports with zero mandatory failures, missing cases, or skips.
