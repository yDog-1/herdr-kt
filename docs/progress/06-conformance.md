# Phase 6. Full verification

Read the [conformance gates](../spec/conformance.md#coverage-and-reporting) and [CI requirements](../spec/ci.md).

- [ ] **VERIFY-01** Reconcile the expected and passing real-server RPC sets. Verify all typed bindings and parameter and result contracts.
  - See the [same-revision RPC, wire, and official evidence baseline and #32 backlog](../conformance/baseline-233.md). Complete the behavior audit, callable binding checks, and parameter and result contract checks before closing this item.
- [ ] **VERIFY-02** Verify every applicable frame, event, capability, and stream transition. Check that all class A and B official tests pass and that class C exclusions leave no SDK coverage gap.
  - Run the [in-tree wire evidence report](../conformance/wire-report.md) to identify gaps. It does not replace the inventory audit.
- [ ] **VERIFY-03** Run the compatibility matrix, security checks, and regressions. Publish coverage and test reports with zero mandatory failures, missing cases, or skips.
  - Use the [stable candidate aggregates](../conformance/stable-report.md) to distinguish invalid input from incomplete evidence. Full stable acceptance remains open under #32.
